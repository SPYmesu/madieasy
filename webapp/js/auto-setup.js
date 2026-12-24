/**
 * JS-порт `CalendarRepository.tryAutoSetup()` и
 * `CurriculumRepository.tryAutoSetup()` из мобилки.
 *
 * Разбирает имя группы, дёргает `/api/{calendar,curriculum}/selectors`
 * для нужного уровня образования, выбирает последний год + подходящие
 * форму/специальность/курс и кладёт календарь/учебный план в кэш.
 *
 * Особенность МАДИ: `years` идут от новых к старым. Свежий год в
 * списке селекторов уже есть, а данных в нём ещё нет — на запрос наш
 * API возвращает 404. Поэтому пробуем текущий год, а следом
 * предыдущий. Глубже одного года не отступаем: график и план
 * позапрошлого года выглядят как настоящие, и отличить их в
 * интерфейсе нельзя.
 */
import { api } from './api.js';
import { store, CACHE_KEYS } from './cache.js';
import {
    parseGroupName, extractSpecialtyCode, LEVEL_ID, FORM_ID,
} from './year-transition.js';
import { madiNow } from './dateutil.js';

/** Для какой группы собраны график и план в кэше. */
export const AUTO_SETUP_GROUP_KEY = 'app.autoSetupGroup';

/**
 * Кладёт календарь группы в кэш; false – не нашёлся. Кэш один на всех: пока искали, группу могли
 * сменить, и `isCurrent` не даёт записать прежнюю поверх новой.
 */
export async function tryAutoSetupCalendar(groupName, isCurrent) {
    const found = await findCalendar(groupName);
    if (!found || !isCurrent()) return false;
    await store.setJson(CACHE_KEYS.calendar, { ...found, group: groupName, cachedAt: Date.now() });
    return true;
}

/** Ищет календарь по имени группы, не трогая кэш: { selection, calendar } или null. */
export async function findCalendar(groupName) {
    const D = (s) => window.__push?.('cal-auto: ' + s);
    D('start "' + groupName + '"');
    const info = parseGroupName(groupName);
    if (!info) { D('parseGroupName=null'); return null; }
    D(`parsed level=${info.level} course=${info.course} form=${info.form} spec=${info.specialtyCode}`);

    const levelId = LEVEL_ID[info.level];
    if (levelId == null) { D('no levelId'); return null; }

    let selectors;
    try {
        D('GET /api/calendar/selectors levelId=' + levelId);
        selectors = await api.calendarSelectors(levelId);
    } catch (e) {
        D('selectors FAIL ' + (e?.message || e));
        return null;
    }
    D(`got selectors: years=${selectors.years?.length} forms=${selectors.forms?.length} spec=${selectors.specialties?.length} courses=${selectors.courses?.length}`);

    const common = resolveCommonFields(selectors, info);
    if (!common) { D('no spec match (code=' + info.specialtyCode + ')'); return null; }
    D(`form=${common.formId} spec=${common.specialtyIds} course=${common.courseNo}`);

    for (const year of (selectors.years || []).slice(0, 2)) for (const specialtyId of common.specialtyIds) {
        D(`try year=${year.id} (${year.displayName}) spec=${specialtyId}…`);
        try {
            const calendar = await api.calendar({
                levelId,
                yearId: year.id,
                formId: common.formId,
                specialtyId,
                courseNo: common.courseNo,
            });
            D('OK year=' + year.id);
            return {
                selection: { levelId, yearId: year.id, formId: common.formId, specialtyId, courseNo: common.courseNo },
                calendar,
            };
        } catch (e) {
            // Любая ошибка, не только 404, — повод попробовать следующую
            // программу или предыдущий год: мобильные tryAutoSetup поступают
            // так же (runCatching без разбора причины), а МАДИ на пустой год
            // отвечает по-разному.
            D(`  year=${year.id} spec=${specialtyId} ${e?.status || e?.message || e}, next…`);
            continue;
        }
    }
    D('all years 404');
    return null;
}

export async function tryAutoSetupCurriculum(groupName, isCurrent) {
    const D = (s) => window.__push?.('cur-auto: ' + s);
    const info = parseGroupName(groupName);
    if (!info) return false;

    const levelId = LEVEL_ID[info.level];
    if (levelId == null) return false;

    let selectors;
    try {
        selectors = await api.curriculumSelectors(levelId);
    } catch (e) {
        D('selectors FAIL ' + (e?.message || e));
        return false;
    }

    const formId = pickFormId(selectors.forms, info);
    if (formId == null) return false;

    const specialties = pickSpecialties(selectors, info);
    if (specialties.length === 0) return false;

    const month = madiNow().getMonth() + 1;
    const isAutumn = (month >= 8 && month <= 12) || month === 1;
    const course = (selectors.courses || []).find(c => c.course === info.course && c.isAutumn === isAutumn)
        || (selectors.courses || []).find(c => c.course === info.course)
        || selectors.courses?.[0];
    if (!course) return false;

    for (const year of (selectors.years || []).slice(0, 2)) for (const specialty of specialties) {
        try {
            const curriculum = await api.curriculum({
                levelId, yearId: year.id, formId,
                specialtyId: specialty.id,
                crsNo: course.id,
                crsSem: course.displayName,
            });
            if (!isCurrent()) return false;
            await store.setJson(CACHE_KEYS.curriculum, {
                selection: { levelId, yearId: year.id, formId, specialtyId: specialty.id, crsNo: course.id, crsSem: course.displayName },
                curriculum,
                cachedAt: Date.now(),
            });
            D('OK year=' + year.id);
            return true;
        } catch (e) {
            // См. tryAutoSetupCalendar: следующий год пробуем на любой
            // ошибке, а не только на 404.
            D(`year=${year.id} ${e?.status || e?.message || e}, next…`);
            continue;
        }
    }
    D('all years 404');
    return false;
}

function pickFormId(forms, info) {
    if (!forms || forms.length === 0) return null;
    const wanted = FORM_ID[info.form];
    const match = forms.find(f => (f?.id ?? null) === wanted) || forms[0];
    return match?.id ?? FORM_ID[match] ?? null;
}

/** Зеркало `GroupNameInfo.pickSpecialties()`: все программы с кодом из имени группы. */
function pickSpecialties(selectors, info) {
    return (selectors.specialties || []).filter(sp =>
        extractSpecialtyCode(sp.displayName) === info.specialtyCode);
}

function resolveCommonFields(selectors, info) {
    const formId = pickFormId(selectors.forms, info);
    if (formId == null) return null;

    const specialtyIds = pickSpecialties(selectors, info).map(sp => sp.id);
    if (specialtyIds.length === 0) return null;

    const courseNo = (selectors.courses || []).find(c => c === info.course)
        || selectors.courses?.[0];
    if (courseNo == null) return null;

    return { formId, specialtyIds, courseNo };
}
