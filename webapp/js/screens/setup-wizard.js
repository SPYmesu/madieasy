/**
 * Общее у учебного графика и учебного плана: экран с сохранённой выборкой
 * и мастер выбора (уровень → год → форма → курс → специальность). Экраны
 * различаются только шагом курса, запросом к API и отрисовкой результата.
 */
import { el, topBar, scaffold, spinner, emptyState, button, iconButton } from '../components.js';
import { isTabRoot } from '../tab-bar.js';
import { ApiError, errorText } from '../api.js';
import { t } from '../i18n.js';
import { back, navigate, currentVisit } from '../router.js';
import { appState } from '../main.js';
import { store, CACHE_KEYS } from '../cache.js';
import { syncNotifications } from '../notifications.js';
import { icons } from '../icons.js';
import { LEVEL_ID, FORM_ID } from '../year-transition.js';

const EDUCATION_LEVELS = [
    { id: LEVEL_ID.BACHELOR, key: 'educationLevelBachelor' },
    { id: LEVEL_ID.SPECIALIST, key: 'educationLevelSpecialist' },
    { id: LEVEL_ID.MASTER, key: 'educationLevelMaster' },
    { id: LEVEL_ID.SECONDARY, key: 'educationLevelSecondary' },
];
const STUDY_FORMS = [
    { id: FORM_ID.DAY, key: 'studyFormDay' },
    { id: FORM_ID.EVENING, key: 'studyFormEvening' },
];

/**
 * Экран сохранённого графика или плана: без выборки — приглашение
 * настроить, с ней — `renderContent(body, data)` и кнопки «Обновить»
 * и «Изменить» в верхней панели.
 *
 * @param {object} o
 * @param {string} o.cacheKey     ключ кэша `{ selection, [field], group, cachedAt }`
 * @param {string} o.field        поле с данными в кэше
 * @param {string} o.setupHref    роут мастера
 * @param {Function} o.fetch      запрос данных по выборке
 * @param {string} o.title        ключ заголовка
 * @param {string} o.emptyText    ключ подписи «не настроено»
 * @param {Function} o.renderContent
 */
export async function renderSelectionScreen({ cacheKey, field, setupHref, fetch, title, emptyText, renderContent }) {
    const body = el('div');
    let cached = await store.getJson(cacheKey, null);
    let refreshing = false;

    function render() {
        body.replaceChildren();
        if (!cached || !cached[field]) {
            body.appendChild(emptyState({
                subtitle: t(emptyText),
                action: button({
                    label: t('calendarSetupConfigure'),
                    onClick: () => navigate(setupHref),
                }),
            }));
            return;
        }
        renderContent(body, cached[field]);
    }

    render();

    // Перезагрузка по сохранённой выборке — то же, что делает кнопка
    // «Обновить» в мобильном экране: без неё обновить данные можно было
    // только пройдя мастер заново.
    async function refresh() {
        if (!cached?.selection || refreshing) return;
        refreshing = true;
        refreshBtn.disabled = true;
        try {
            const data = await fetch(cached.selection);
            const now = await store.getJson(cacheKey, null);
            // Пока грузилось, мастер или автонастройка могли записать другую выборку – прежней её не затираем.
            // Та же выборка бывает и у новой группы, поэтому остальное берём из записанного.
            if (now && JSON.stringify(now.selection) !== JSON.stringify(cached.selection)) cached = now;
            else {
                cached = { ...(now || cached), [field]: data, cachedAt: Date.now() };
                // Записи нет: её удалили или она не прочиталась. Показываем свежее, но не пишем.
                if (now) await store.setJson(cacheKey, cached);
            }
        } catch { /* не вышло — оставляем прежние данные */ }
        refreshing = false;
        refreshBtn.disabled = false;
        render();
    }

    const refreshBtn = iconButton({ label: t('refresh'), glyph: icons.refresh(), onClick: refresh });
    const editBtn = iconButton({ label: 'edit', glyph: icons.edit(), onClick: () => navigate(setupHref) });

    return scaffold({
        topBar: topBar({ title: t(title), onBack: isTabRoot() ? null : back, actions: [refreshBtn, editBtn] }),
        children: [body],
    });
}

/** Номер последнего «Применить» по ключу кэша: ответ более раннего новый выбор не затирает. */
const applySeq = new Map();

/**
 * Мастер выборки. Курс у графика — номер, у плана — пара «курс/семестр»,
 * поэтому шаг курса задаёт экран: `courseStep = { title, label, same }`.
 * `selection(base, course)` собирает выборку, она же уходит в `fetch`.
 */
export async function renderSetupWizard({ cacheKey, field, fetch, title, loadLevels, loadSelectors, courseStep, selection }) {
    const wiz = {
        levels: EDUCATION_LEVELS,
        levelId: null,
        selectors: null,
        yearId: null,
        formId: null,
        specialtyId: null,
        course: null,
        loading: false,
        error: null,
        applying: false,
    };
    const body = el('div');
    const visit = currentVisit();

    const canApply = () => wiz.levelId != null && wiz.yearId != null && wiz.formId != null &&
                           wiz.specialtyId != null && wiz.course != null;

    async function reloadSelectors() {
        wiz.selectors = null;
        wiz.yearId = wiz.formId = wiz.specialtyId = wiz.course = null;
        wiz.loading = true;
        wiz.error = null;
        render();
        try {
            wiz.selectors = await loadSelectors(wiz.levelId);
            // Разумные значения по умолчанию: первый пункт каждого списка.
            wiz.yearId = wiz.selectors.years?.[0]?.id || null;
            wiz.formId = wiz.selectors.forms?.[0]?.id || wiz.selectors.forms?.[0] || null;
            // Специальность выбирает человек: подставить первую попавшуюся
            // значит показать чужой учебный план как свой.
            wiz.course = wiz.selectors.courses?.[0] || null;
        } catch (e) {
            wiz.error = errorText(e);
        } finally {
            wiz.loading = false;
            render();
        }
    }

    async function apply() {
        if (!canApply()) return;
        wiz.applying = true; wiz.error = null; render();
        const seq = (applySeq.get(cacheKey) || 0) + 1;
        applySeq.set(cacheKey, seq);
        try {
            const sel = selection({
                levelId: wiz.levelId,
                yearId: wiz.yearId,
                formId: wiz.formId,
                specialtyId: wiz.specialtyId,
            }, wiz.course);
            const groupName = () => appState.selectedGroup.get()?.name;
            const group = groupName();
            const data = await fetch(sel);
            // Пока грузилось, группу сменили: график прежней лёг бы под именем новой.
            if (groupName() !== group || applySeq.get(cacheKey) !== seq) return;
            const saved = await store.setJson(cacheKey, { selection: sel, [field]: data, group, cachedAt: Date.now() });
            if (!saved) throw new Error(t('loadingError'));
            if (cacheKey === CACHE_KEYS.calendar) syncNotifications();
            // Из мастера уже ушли – «назад» снял бы другой экран, в том числе заново открытый мастер.
            if (currentVisit() === visit) back();
        } catch (e) {
            wiz.error = (e instanceof ApiError && e.status === 404)
                ? t('noDataForSelection')
                : errorText(e);
        } finally {
            wiz.applying = false;
            render();
        }
    }

    // Мастер по шагу за раз: полоска шагов, выбранное на прошлых шагах —
    // плашками сверху (нажатие возвращает к шагу), варианты текущего шага и
    // «Назад / Далее». На последнем шаге «Далее» применяет выбор. Зеркало StudySetupScreen.
    let step = 0;
    const formLabel = (fid) => {
        const meta = STUDY_FORMS.find(sf => sf.id === fid);
        return meta ? t(meta.key) : `forma ${fid}`;
    };
    function steps() {
        const sel = wiz.selectors || {};
        const level = wiz.levels.find(l => l.id === wiz.levelId);
        return [
            {
                title: t('stepEducationLevel'),
                picked: level ? t(level.key) : null,
                options: wiz.levels.map(lvl => [t(lvl.key), wiz.levelId === lvl.id, () => { wiz.levelId = lvl.id; reloadSelectors(); }]),
            },
            {
                title: t('stepYear'),
                picked: (sel.years || []).find(y => y.id === wiz.yearId)?.displayName || null,
                options: (sel.years || []).map(y => [y.displayName, wiz.yearId === y.id, () => { wiz.yearId = y.id; render(); }]),
            },
            {
                title: t('stepForm'),
                picked: wiz.formId != null ? formLabel(wiz.formId) : null,
                options: (sel.forms || []).map(f => {
                    const fid = f.id != null ? f.id : f;
                    return [formLabel(fid), wiz.formId === fid, () => { wiz.formId = fid; render(); }];
                }),
            },
            {
                title: t(courseStep.title),
                picked: wiz.course != null ? courseStep.label(wiz.course) : null,
                options: (sel.courses || []).map(c => [courseStep.label(c), courseStep.same(wiz.course, c), () => { wiz.course = c; render(); }]),
            },
            {
                title: t('stepSpecialty'),
                picked: (sel.specialties || []).find(sp => sp.id === wiz.specialtyId)?.displayName || null,
                options: (sel.specialties || []).map(sp => [sp.displayName, wiz.specialtyId === sp.id, () => { wiz.specialtyId = sp.id; render(); }]),
            },
        ];
    }

    function render() {
        body.replaceChildren();
        const all = steps();
        const current = all[step];
        const last = step === all.length - 1;
        // Дальше первого шага — только когда селекторы уровня загрузились.
        const canNext = current.picked != null && !wiz.loading && !wiz.applying && (step > 0 || wiz.selectors);

        body.appendChild(el('div.wizard-steps', null, ...all.map((_, i) => el(`i${i <= step ? '.done' : ''}`))));
        if (step > 0) {
            body.appendChild(el('div.wizard-picked', null, ...all.slice(0, step).map((done, i) =>
                el('button', { type: 'button', onClick: () => { step = i; render(); } }, `${done.title}: `, el('b', null, done.picked || '')))));
        }
        body.appendChild(el('h2.menu-section-title', null, `${t('stepOf', { n: step + 1, total: all.length })}. ${current.title}`));
        if (wiz.loading) {
            body.appendChild(el('div.center-pad', null, spinner()));
        } else {
            body.appendChild(el('div.wizard-options', { role: 'radiogroup' }, ...current.options.map(([label, selected, onPick]) =>
                el('button.wizard-option', { type: 'button', role: 'radio', 'aria-checked': String(selected), onClick: onPick },
                    el('span', null, label), el('span.radio')))));
        }
        if (wiz.error) body.appendChild(el('div.error-banner', null, wiz.error));
        body.appendChild(el('div.sheet-actions.wizard-actions', null,
            step > 0 ? el('button.btn.btn-text', { type: 'button', onClick: () => { step--; render(); } }, t('wizardBack')) : null,
            button({
                label: wiz.applying ? '...' : (last ? t('apply') : t('wizardNext')),
                onClick: () => { if (last) apply(); else { step++; render(); } },
                disabled: !canNext,
            }),
        ));
    }
    render();

    // Набор уровней у МАДИ время от времени короче нашего. Подрезаем список
    // по факту, но ждать ответа не заставляем: мастер открывается сразу.
    loadLevels().then(list => {
        const ids = new Set((list || []).map(l => l.id));
        const known = EDUCATION_LEVELS.filter(l => ids.has(l.id));
        if (known.length && known.length !== wiz.levels.length) {
            wiz.levels = known;
            render();
        }
    }).catch(() => {});

    return scaffold({
        topBar: topBar({ title: t(title), onBack: back }),
        children: [body],
    });
}
