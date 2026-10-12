/**
 * Общее у учебного графика и учебного плана: экран с сохранённой выборкой
 * и мастер выбора (уровень → год → форма → курс → специальность). Экраны
 * различаются только шагом курса, запросом к API и отрисовкой результата.
 */
import { el, topBar, scaffold, spinner, emptyState, button, iconButton } from '../components.js';
import { isTabRoot } from '../tab-bar.js';
import { ApiError, errorText } from '../api.js';
import { t } from '../i18n.js';
import { back, navigate } from '../router.js';
import { store } from '../cache.js';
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
 * @param {string} o.cacheKey     ключ кэша `{ selection, [field], cachedAt }`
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
            cached = { ...cached, [field]: data, cachedAt: Date.now() };
            await store.setJson(cacheKey, cached);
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
        try {
            const sel = selection({
                levelId: wiz.levelId,
                yearId: wiz.yearId,
                formId: wiz.formId,
                specialtyId: wiz.specialtyId,
            }, wiz.course);
            const data = await fetch(sel);
            await store.setJson(cacheKey, { selection: sel, [field]: data, cachedAt: Date.now() });
            history.back();
        } catch (e) {
            wiz.error = (e instanceof ApiError && e.status === 404)
                ? t('noDataForSelection')
                : errorText(e);
        } finally {
            wiz.applying = false;
            render();
        }
    }

    const sectionTitle = (txt) => el('div.section-title', null, txt);
    const optionRow = (label, selected, onClick) =>
        el(`div.card.clickable.picker-row${selected ? '.selected' : ''}`, { onClick },
            el('div.picker-label', null, label),
            selected ? el('div.picker-check', null, icons.check()) : null,
        );

    function render() {
        body.replaceChildren();
        body.appendChild(sectionTitle(t('stepEducationLevel')));
        for (const lvl of wiz.levels) {
            body.appendChild(optionRow(t(lvl.key), wiz.levelId === lvl.id, () => {
                wiz.levelId = lvl.id;
                reloadSelectors();
            }));
        }
        // Спиннер занимает место следующих шагов, а не всего экрана: уже
        // сделанный выбор уровня прятать не за чем.
        if (wiz.loading) {
            body.appendChild(el('div.center-pad', null, spinner()));
        } else if (wiz.selectors) {
            const sel = wiz.selectors;
            body.appendChild(sectionTitle(t('stepYear')));
            for (const y of sel.years || []) {
                body.appendChild(optionRow(y.displayName, wiz.yearId === y.id, () => { wiz.yearId = y.id; render(); }));
            }
            body.appendChild(sectionTitle(t('stepForm')));
            for (const f of sel.forms || []) {
                const fid = f.id != null ? f.id : f;
                const formMeta = STUDY_FORMS.find(sf => sf.id === fid);
                const label = formMeta ? t(formMeta.key) : `forma ${fid}`;
                body.appendChild(optionRow(label, wiz.formId === fid, () => { wiz.formId = fid; render(); }));
            }
            body.appendChild(sectionTitle(t(courseStep.title)));
            for (const c of sel.courses || []) {
                body.appendChild(optionRow(courseStep.label(c), courseStep.same(wiz.course, c), () => { wiz.course = c; render(); }));
            }
            body.appendChild(sectionTitle(t('stepSpecialty')));
            for (const sp of sel.specialties || []) {
                body.appendChild(optionRow(sp.displayName, wiz.specialtyId === sp.id, () => { wiz.specialtyId = sp.id; render(); }));
            }
        }
        if (wiz.error) body.appendChild(el('div.error-banner', null, wiz.error));
        body.appendChild(el('div.wizard-actions', null,
            button({
                label: wiz.applying ? '...' : t('apply'),
                onClick: apply,
                disabled: !canApply() || wiz.applying,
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
