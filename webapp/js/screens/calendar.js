import { el } from '../components.js';
import { api } from '../api.js';
import { currentStrings } from '../i18n.js';
import { dateFromIso, formatDateDot, periodText } from '../dateutil.js';
import { renderSelectionScreen, renderSetupWizard } from './setup-wizard.js';
import { CACHE_KEYS } from '../cache.js';

const CALENDAR = {
    cacheKey: CACHE_KEYS.calendar,
    field: 'calendar',
    setupHref: '#/settings/calendar/setup',
    fetch: api.calendar,
};

/** «2026-09-01» → «01.09.2026», как в мобильном экране календаря. */
const fmt = (iso) => (iso ? formatDateDot(dateFromIso(iso)) : '');

export function renderCalendar() {
    return renderSelectionScreen({
        ...CALENDAR,
        title: 'calendarTitle',
        emptyText: 'academicCalendarNotConfigured',
        renderContent: renderCalendarBody,
    });
}

export function renderCalendarSetup() {
    return renderSetupWizard({
        ...CALENDAR,
        title: 'calendarSetupTitle',
        loadLevels: api.calendarLevels,
        loadSelectors: api.calendarSelectors,
        courseStep: { title: 'stepCourse', label: String, same: (a, b) => a === b },
        selection: (base, course) => ({ ...base, courseNo: course }),
    });
}

function renderCalendarBody(body, c) {
    const s = currentStrings();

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
