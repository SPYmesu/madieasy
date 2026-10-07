import { el, topBar, scaffold, spinner, emptyState, button } from '../components.js';
import { api, ApiError } from '../api.js';
import { t, currentStrings } from '../i18n.js';
import { back, navigate } from '../router.js';
import { store } from '../cache.js';
import { icons } from '../icons.js';
import { dateFromIso, formatDateDot, periodText } from '../dateutil.js';

const CALENDAR_CACHE_KEY = 'app.cachedCalendar';

/** «2026-09-01» → «01.09.2026», как в мобильном экране календаря. */
const fmt = (iso) => (iso ? formatDateDot(dateFromIso(iso)) : '');

/** Недоступность МАДИ показываем подсказкой про VPN, а не сырым текстом ошибки. */
const madiError = (e) => (e instanceof ApiError && e.code === 'madi_unavailable')
    ? t('networkErrorMessage')
    : (e?.message || t('loadingError'));

export async function renderCalendar() {
    const body = el('div');
    let cached = await store.getJson(CALENDAR_CACHE_KEY, null);
    let refreshing = false;

    function render() {
        body.replaceChildren();
        if (!cached || !cached.calendar) {
            body.appendChild(emptyState({
                subtitle: t('academicCalendarNotConfigured'),
                action: button({
                    label: t('calendarSetupConfigure'),
                    onClick: () => navigate('#/settings/calendar/setup'),
                }),
            }));
            return;
        }

        const s = currentStrings();
        const c = cached.calendar;

        // Карточка-сводка
        const metaRows = el('div.meta-rows');
        const addRow = (label, value) => {
            if (!value) return;
            metaRows.appendChild(el('div.meta-row', null,
                el('span.meta-label', null, label),
                el('span.meta-value', null, value),
            ));
        };
        addRow(s.standard, c.meta?.standard);
        addRow(s.educationLevel, c.meta?.level);
        addRow(s.academicYear, c.meta?.year);
        addRow(s.studyForm, c.meta?.form);
        if (c.meta?.course) addRow(s.course, String(c.meta.course));
        if (c.meta?.semester1Start) addRow(s.semester1Start, fmt(c.meta.semester1Start));
        if (c.meta?.semester2Start) addRow(s.semester2Start, fmt(c.meta.semester2Start));

        const metaCard = el('div.card', null,
            el('div.section-subtitle', null, s.academicMeta),
            metaRows,
        );

        // Главное — что идёт сейчас и семестры; стандарт и форма обучения
        // нужны редко, поэтому они в конце. Зеркало CalendarScreen.kt.
        const period = periodText(c, new Date());
        if (period) body.appendChild(el('div.calendar-period', null, period));

        // Праздники
        let holidaysCard = null;
        if (c.holidays && c.holidays.length > 0) {
            const list = el('div');
            for (const h of c.holidays) {
                const text = h.start === h.end ? fmt(h.start) : `${fmt(h.start)} – ${fmt(h.end)}`;
                list.appendChild(el('div.holiday-row', null, text));
            }
            holidaysCard = el('div.card.holidays-card', null,
                el('div.section-subtitle.error', null, s.holidaysSection),
                list,
            );
        }

        // Семестры
        for (const sem of c.semesters || []) {
            const semCard = el('div.card');
            semCard.appendChild(el('div.section-subtitle.primary', null,
                sem.number === 1 ? s.semester1 : s.semester2));
            for (const act of sem.activities || []) {
                const label = activityLabel(act.type, act.rawTitle, s);
                const color = activityColor(act.type);
                // Одна дата вместо «X – X» — как в мобильном экране.
                const dateText = act.end && act.end !== act.start
                    ? `${fmt(act.start)} – ${fmt(act.end)}`
                    : fmt(act.start);
                semCard.appendChild(el('div.activity-row',
                    null,
                    el(`div.activity-bar.activity-${color}`),
                    el('div.activity-text', null,
                        el('div.activity-title', null, label),
                        el('div.activity-date', null, dateText),
                    ),
                ));
            }
            body.appendChild(semCard);
        }
        if (holidaysCard) body.appendChild(holidaysCard);
        body.appendChild(metaCard);
    }

    render();

    // Перезагрузка графика по сохранённой выборке — то же, что делает
    // кнопка «Обновить» в мобильном экране: без неё обновить график можно
    // было только пройдя мастер заново.
    async function refresh() {
        if (!cached?.selection || refreshing) return;
        refreshing = true;
        refreshBtn.disabled = true;
        try {
            const calendar = await api.calendar(cached.selection);
            cached = { ...cached, calendar, cachedAt: Date.now() };
            await store.setJson(CALENDAR_CACHE_KEY, cached);
        } catch { /* не вышло — оставляем прежний график */ }
        refreshing = false;
        refreshBtn.disabled = false;
        render();
    }

    const refreshBtn = el('button.icon-btn', {
        onClick: refresh,
        'aria-label': t('refresh'),
    }, icons.refresh());

    const editBtn = el('button.icon-btn', {
        onClick: () => navigate('#/settings/calendar/setup'),
        'aria-label': 'edit',
    }, icons.edit());

    return scaffold({
        topBar: topBar({ title: t('calendarTitle'), onBack: back, actions: [refreshBtn, editBtn] }),
        children: [body],
    });
}

function activityLabel(type, raw, s) {
    return ({
        SEMESTER_START: s.activitySemesterStart,
        THEORY: s.activityTheory,
        EXAM_SESSION: s.activityExamSession,
        INTERNSHIP_PRODUCTION: s.activityInternshipProduction,
        INTERNSHIP_ACADEMIC: s.activityInternshipAcademic,
        VACATION: s.activityVacation,
        OTHER: raw,
    })[type] || raw;
}
function activityColor(type) {
    return ({
        THEORY: 'primary',
        EXAM_SESSION: 'error',
        INTERNSHIP_PRODUCTION: 'tertiary',
        INTERNSHIP_ACADEMIC: 'tertiary',
        VACATION: 'secondary',
        SEMESTER_START: 'muted',
        OTHER: 'muted',
    })[type] || 'muted';
}

const EDUCATION_LEVELS = [
    { id: 2, key: 'educationLevelBachelor' },
    { id: 5, key: 'educationLevelSpecialist' },
    { id: 8, key: 'educationLevelMaster' },
    { id: 3, key: 'educationLevelSecondary' },
];
const STUDY_FORMS = [
    { id: 1, key: 'studyFormDay' },
    { id: 2, key: 'studyFormEvening' },
];

export async function renderCalendarSetup() {
    const wiz = {
        levels: EDUCATION_LEVELS,
        levelId: null,
        selectors: null,
        yearId: null,
        formId: null,
        specialtyId: null,
        courseNo: null,
        loading: false,
        error: null,
        applying: false,
    };
    const body = el('div');

    async function loadSelectors() {
        wiz.selectors = null;
        wiz.yearId = wiz.formId = wiz.specialtyId = wiz.courseNo = null;
        wiz.loading = true;
        wiz.error = null;
        render();
        try {
            wiz.selectors = await api.calendarSelectors(wiz.levelId);
            // Разумные значения по умолчанию: первый пункт каждого списка
            wiz.yearId = wiz.selectors.years?.[0]?.id || null;
            wiz.formId = wiz.selectors.forms?.[0]?.id || wiz.selectors.forms?.[0] || null;
            // Специальность выбирает человек — см. curriculum.js.
            wiz.courseNo = wiz.selectors.courses?.[0] || null;
        } catch (e) {
            wiz.error = madiError(e);
        } finally {
            wiz.loading = false;
            render();
        }
    }

    async function apply() {
        if (wiz.levelId == null || wiz.yearId == null || wiz.formId == null ||
            wiz.specialtyId == null || wiz.courseNo == null) return;
        wiz.applying = true; wiz.error = null; render();
        try {
            const calendar = await api.calendar({
                levelId: wiz.levelId,
                yearId: wiz.yearId,
                formId: wiz.formId,
                specialtyId: wiz.specialtyId,
                courseNo: wiz.courseNo,
            });
            await store.setJson(CALENDAR_CACHE_KEY, {
                selection: { levelId: wiz.levelId, yearId: wiz.yearId, formId: wiz.formId, specialtyId: wiz.specialtyId, courseNo: wiz.courseNo },
                calendar,
                cachedAt: Date.now(),
            });
            history.back();
        } catch (e) {
            wiz.error = (e instanceof ApiError && e.status === 404)
                ? t('noDataForSelection')
                : madiError(e);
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
                loadSelectors();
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
            body.appendChild(sectionTitle(t('stepCourse')));
            for (const c of sel.courses || []) {
                body.appendChild(optionRow(String(c), wiz.courseNo === c, () => { wiz.courseNo = c; render(); }));
            }
            body.appendChild(sectionTitle(t('stepSpecialty')));
            for (const sp of sel.specialties || []) {
                body.appendChild(optionRow(sp.displayName, wiz.specialtyId === sp.id, () => { wiz.specialtyId = sp.id; render(); }));
            }
        }
        if (wiz.error) {
            body.appendChild(el('div.error-banner', null, wiz.error));
        }
        const canApply = wiz.levelId != null && wiz.yearId != null && wiz.formId != null &&
                         wiz.specialtyId != null && wiz.courseNo != null;
        body.appendChild(el('div.wizard-actions', null,
            button({
                label: wiz.applying ? '...' : t('apply'),
                onClick: apply,
                disabled: !canApply || wiz.applying,
            }),
        ));
    }
    render();

    // Набор уровней у МАДИ время от времени короче нашего. Подрезаем список
    // по факту, но ждать ответа не заставляем: мастер открывается сразу.
    api.calendarLevels().then(list => {
        const ids = new Set((list || []).map(l => l.id));
        const known = EDUCATION_LEVELS.filter(l => ids.has(l.id));
        if (known.length && known.length !== wiz.levels.length) {
            wiz.levels = known;
            render();
        }
    }).catch(() => {});

    return scaffold({
        topBar: topBar({ title: t('calendarSetupTitle'), onBack: back }),
        children: [body],
    });
}
