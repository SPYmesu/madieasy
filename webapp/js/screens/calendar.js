import { el } from '../components.js';
import { api } from '../api.js';
import { currentStrings, t } from '../i18n.js';
import { dateFromIso, formatDateDot, periodText, currentPeriod, examSession, dayMonth, epochDays, todayLocal, isoDate } from '../dateutil.js';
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

/** «1.09 – 29.12»: год и так понятен из семестра. */
function shortDates(act) {
    const short = (iso) => { const [, m, d] = iso.split('-'); return `${Number(d)}.${m}`; };
    return act.end && act.end !== act.start ? `${short(act.start)} – ${short(act.end)}` : short(act.start);
}

const days = (fromIso, toIso) => epochDays(dateFromIso(toIso)) - epochDays(dateFromIso(fromIso));
const sectionTitle = (text) => el('h2.menu-section-title', null, text);

function renderCalendarBody(body, c) {
    const s = currentStrings();
    const today = todayLocal();
    const todayIso = isoDate(today);
    const wrap = el('div.calendar-body');

    // Главное — что идёт сейчас и сколько до сессии; стандарт и форма
    // обучения нужны редко, поэтому они в конце. Зеркало CalendarScreen.kt.
    const period = currentPeriod(c, today);
    if (period) {
        const act = period.activity;
        const card = el('section.now-card', null, el('h2', null, periodText(c, today)));
        if (period.isNow && act.end && act.end > act.start) {
            const share = Math.min(1, Math.max(0, days(act.start, todayIso) / days(act.start, act.end)));
            card.appendChild(el('div.now-progress', null, el('span', { style: { width: `${share * 100}%` } })));
        }
        const session = examSession(c, today);
        const untilSession = session ? days(todayIso, session.start) : 0;
        if (untilSession > 0) card.appendChild(el('span.now-chip', null, t('sessionInDays', { n: untilSession })));
        wrap.appendChild(card);
    }

    // Семестры: сроки, полоса периодов в масштабе времени с отметкой «сегодня»
    // и периоды строками — идущий выделен.
    for (const sem of c.semesters || []) {
        wrap.appendChild(sectionTitle(sem.number === 1 ? s.semester1 : s.semester2));
        const card = el('section.sem-card');
        const spans = (sem.activities || []).filter(a => a.end && a.type !== 'SEMESTER_START');
        if (spans.length) {
            const start = spans.map(a => a.start).sort()[0];
            const end = spans.map(a => a.end).sort().at(-1);
            const total = days(start, end) + 1;
            card.appendChild(el('div.sem-range', null, `${dayMonth(dateFromIso(start))} – ${dayMonth(dateFromIso(end))}`));
            const line = el('div.sem-line', null, ...spans.map(a =>
                el(`i.activity-${activityColor(a.type)}`, { style: { flexGrow: String(days(a.start, a.end) + 1) } })));
            const track = el('div.sem-track', null, line);
            if (todayIso >= start && todayIso <= end) {
                track.appendChild(el('span.sem-today', { style: { left: `${(days(start, todayIso) / total) * 100}%` } }));
            }
            card.appendChild(track);
        }
        for (const act of sem.activities || []) {
            const current = act.end && act.start <= todayIso && todayIso <= act.end;
            card.appendChild(el(`div.sem-row${current ? '.current' : ''}`, null,
                el(`i.activity-${activityColor(act.type)}`),
                el('b', null, activityLabel(act.type, act.rawTitle, s)),
                el('span', null, shortDates(act)),
            ));
        }
        wrap.appendChild(card);
    }

    // Праздники — плашками.
    if (c.holidays && c.holidays.length > 0) {
        wrap.appendChild(sectionTitle(s.holidaysSection));
        wrap.appendChild(el('div.holiday-chips', null, ...c.holidays.map(h => el('span', null,
            h.start === h.end ? dayMonth(dateFromIso(h.start)) : `${dayMonth(dateFromIso(h.start))} – ${dayMonth(dateFromIso(h.end))}`))));
    }

    // Параметры графика — в самом низу.
    const rows = [
        [s.educationLevel, c.meta?.level],
        [s.academicYear, c.meta?.year],
        [s.studyForm, c.meta?.form],
        [s.course, c.meta?.course ? String(c.meta.course) : ''],
        [s.standard, c.meta?.standard],
        [s.semester1Start, c.meta?.semester1Start ? fmt(c.meta.semester1Start) : ''],
        [s.semester2Start, c.meta?.semester2Start ? fmt(c.meta.semester2Start) : ''],
    ].filter(([, v]) => v);
    wrap.appendChild(sectionTitle(t('calendarParams')));
    wrap.appendChild(el('div.kv-card', null, ...rows.map(([k, v]) => el('div', null, el('span', null, k), el('b', null, v)))));
    body.appendChild(wrap);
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
