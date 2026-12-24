/**
 * Хелперы для работы с датами. Зеркалят логику из shared/Schedule.kt
 * и ScheduleScreen.kt из мобилки — важно, чтобы расписание на двух
 * платформах считалось одинаково.
 */

import { store, CACHE_KEYS } from './cache.js';
import { t, currentStrings } from './i18n.js';

// Расписание МАДИ московское: «сегодня», идущая пара и тип недели считаются по
// Москве, где бы ни был человек. Зеркало MadiTimeZone в мобилке.
let moscowParts = null;
try {
    moscowParts = new Intl.DateTimeFormat('en-CA', {
        timeZone: 'Europe/Moscow', hourCycle: 'h23',
        year: 'numeric', month: '2-digit', day: '2-digit',
        hour: '2-digit', minute: '2-digit', second: '2-digit',
    });
} catch { /* WebView без поясов в Intl — остаёмся на часах устройства */ }

/**
 * «Сейчас» по Москве как обычная Date: её getDate/getHours/getDay — московские
 * дата и время. Сравнивать её можно с такими же «наивными» датами (полночь
 * todayLocal, `exam.dateTime` без пояса), но не с моментами вроде Date.now().
 */
export function madiNow(moment = new Date()) {
    if (!moscowParts) return new Date(moment);
    const p = {};
    for (const { type, value } of moscowParts.formatToParts(moment)) p[type] = +value;
    return new Date(p.year, p.month - 1, p.day, p.hour, p.minute, p.second);
}

export function todayLocal() {
    const d = madiNow();
    d.setHours(0, 0, 0, 0);
    return d;
}

export function addDays(date, n) {
    const d = new Date(date);
    d.setDate(d.getDate() + n);
    return d;
}

/** 0 = понедельник, …, 6 = воскресенье. Тот же индекс, что и `LocalDate.dayOfWeek.isoDayNumber - 1` в Compose. */
export function dayIndex(date) {
    return (date.getDay() + 6) % 7;
}

export function isoDayNumber(date) {
    return ((date.getDay() + 6) % 7) + 1;
}

/** Дни с эпохи. Считаем относительно полуночи UTC — совместимо с Compose `LocalDate.toEpochDays()`. */
export function epochDays(date) {
    const ms = Date.UTC(date.getFullYear(), date.getMonth(), date.getDate());
    return Math.floor(ms / 86400000);
}

export function isSameDate(a, b) {
    return a.getFullYear() === b.getFullYear() &&
           a.getMonth() === b.getMonth() &&
           a.getDate() === b.getDate();
}

/** Возвращает понедельник той недели, в которую попадает `date`. */
export function startOfWeek(date) {
    return addDays(date, -dayIndex(date));
}

/**
 * Разбирает «YYYY-MM-DD» в локальную дату. `new Date(iso)` для строки
 * без времени даёт UTC-полночь, и в поясах западнее Гринвича день
 * съезжает назад.
 */
export function dateFromIso(iso) {
    const m = /^(\d{4})-(\d{2})-(\d{2})/.exec(String(iso || ''));
    if (!m) return new Date(iso);
    return new Date(+m[1], +m[2] - 1, +m[3]);
}

/** Форматирует дату как «01.09.2025». */
export function formatDateDot(date) {
    return date.toLocaleDateString('ru-RU', { day: '2-digit', month: '2-digit', year: 'numeric' });
}

/** Разбирает диапазон вида «HH:MM-HH:MM» (с любым видом тире) в `{ start, end }` в минутах. */
export function parseTimeRange(timeStr) {
    if (!timeStr) return null;
    const parts = timeStr.split(/[-–—]/).map(s => s.trim());
    if (parts.length !== 2) return null;
    const toMin = (t) => {
        const hm = t.split(':');
        if (hm.length !== 2) return null;
        const h = parseInt(hm[0].trim(), 10);
        const m = parseInt(hm[1].trim(), 10);
        if (isNaN(h) || isNaN(m)) return null;
        if (h < 0 || h > 23 || m < 0 || m > 59) return null;
        return h * 60 + m;
    };
    const s = toMin(parts[0]);
    const e = toMin(parts[1]);
    if (s == null || e == null) return null;
    return { start: s, end: e };
}

export function currentMinutes() {
    const d = madiNow();
    return d.getHours() * 60 + d.getMinutes();
}

/** Возвращает NUMERATOR | DENOMINATOR | UNKNOWN для `date`. Аналог `weekTypeForDate` из ScheduleScreen.kt. */
export function weekTypeForDate(today, date, currentWeekType, weekCalendar) {
    if (weekCalendar && weekCalendar.length > 0) {
        const day = date.getDate();
        const month = date.getMonth() + 1;
        for (const e of weekCalendar) {
            if (dateInEntry(day, month, e)) return e.type;
        }
    }
    if (currentWeekType === 'UNKNOWN') return 'UNKNOWN';
    const todayMonday = startOfWeek(today);
    const dateMonday  = startOfWeek(date);
    const weeksDiff   = Math.floor((epochDays(dateMonday) - epochDays(todayMonday)) / 7);
    if (weeksDiff % 2 === 0) return currentWeekType;
    return currentWeekType === 'NUMERATOR' ? 'DENOMINATOR' : 'NUMERATOR';
}

/**
 * Считает тип недели «руками», когда ни эндпоинт, ни календарь не
 * помогли. Якорь — 1 сентября, это неделя 1 (числитель); дальше
 * отсчитываем целые недели от понедельника и смотрим чётность. Это
 * лучше, чем показать разом и числитель, и знаменатель. Зеркалит
 * `fallbackWeekType()` из ScheduleViewModel.
 */
export function fallbackWeekType(date) {
    const academicYear = date.getMonth() + 1 >= 9 ? date.getFullYear() : date.getFullYear() - 1;
    const sep1 = new Date(academicYear, 8, 1);
    const weeks = Math.floor((epochDays(startOfWeek(date)) - epochDays(startOfWeek(sep1))) / 7);
    return weeks % 2 === 0 ? 'NUMERATOR' : 'DENOMINATOR';
}

function dateInEntry(day, month, e) {
    if (e.startMonth === e.endMonth) {
        return month === e.startMonth && day >= e.startDay && day <= e.endDay;
    }
    return (month === e.startMonth && day >= e.startDay) ||
           (month === e.endMonth && day <= e.endDay);
}

const RU_DAY_NAMES_LC = ['понедельник', 'вторник', 'среда', 'четверг', 'пятница', 'суббота'];

/** Ищет нужный DaySchedule по русскому названию дня недели (парсер хранит названия по-русски). */
export function findDaySchedule(weekSchedule, dayIdx) {
    if (!weekSchedule || dayIdx >= 6) return null;
    const target = RU_DAY_NAMES_LC[dayIdx];
    return weekSchedule.days.find(d => d.dayOfWeek && d.dayOfWeek.toLowerCase().includes(target)) || null;
}

/**
 * С какого из показанных дней ([days] – индексы от понедельника по порядку) открыть неделю:
 * сегодня или ближайший следующий с парами; до конца недели пар нет – с начала. Зеркало startDayPosition в Compose.
 */
export function startDayPosition(days, today) {
    return Math.max(0, days.findIndex(d => d >= today));
}

/** Индекс дня 0..5 по русскому названию из парсера, или -1. */
export function dayIndexOfName(name) {
    const lower = (name || '').toLowerCase();
    return RU_DAY_NAMES_LC.findIndex(n => lower.includes(n));
}

/** Тип недели на [today] по кэшу расписания: тип в нём относится к неделе записи, а не к сегодняшней. */
export function cachedWeekType(cached, today) {
    return weekTypeForDate(madiNow(new Date(cached.cachedAt || Date.now())), today, cached.weekType || 'UNKNOWN', cached.weekCalendar);
}

/**
 * Тип текущей недели для экранов без своей загрузки (сравнение, преподаватель):
 * из кэша экрана расписания, сдвинутый от дня записи к сегодняшнему. Кэша нет
 * (выбран преподаватель или заочка) — считаем от 1 сентября.
 */
export async function currentWeekType() {
    const cached = await store.getJson(CACHE_KEYS.schedule, null).catch(() => null);
    const today = madiNow();
    const wt = cached ? cachedWeekType(cached, today) : 'UNKNOWN';
    return wt === 'UNKNOWN' ? fallbackWeekType(today) : wt;
}

const PERIOD_KEYS = {
    THEORY: 'periodTheory', EXAM_SESSION: 'periodSession', VACATION: 'periodVacation',
    INTERNSHIP_PRODUCTION: 'periodInternship', INTERNSHIP_ACADEMIC: 'periodInternship',
};

/**
 * «Сейчас занятия, до 29 декабря» / «Дальше сессия с 30 декабря» по учебному
 * графику, или null. Зеркало currentPeriod + periodText из shared.
 */
export function periodText(calendar, today) {
    const period = currentPeriod(calendar, today);
    if (!period) return null;
    const p = period.activity;
    return t(period.isNow ? 'periodNow' : 'periodNext', {
        what: t(PERIOD_KEYS[p.type]),
        date: dayMonth(dateFromIso(period.isNow ? p.end : p.start)),
    });
}

/** Что идёт по графику на `today`, иначе что начнётся следующим: `{ activity, isNow }` или null. Зеркало AcademicCalendar.currentPeriod. */
export function currentPeriod(calendar, today) {
    const iso = isoDate(today);
    const periods = (calendar?.semesters || []).flatMap(s => s.activities || [])
        .filter(a => PERIOD_KEYS[a.type] && a.end);
    const now = periods.find(a => a.start <= iso && iso <= a.end);
    if (now) return { activity: now, isNow: true };
    if (calendar && inSemesterWithoutRanges(iso, calendar)) return null;
    const next = periods.filter(a => a.start > iso).sort((a, b) => a.start.localeCompare(b.start))[0];
    // Ближайший семестр без интервалов: занятия там идут с его начала, раньше любого найденного периода.
    const bareStart = calendar && semesterStarts(calendar).find(s => s > iso && inSemesterWithoutRanges(s, calendar));
    if (bareStart && (!next || bareStart < next.start)) {
        return { activity: { start: bareStart, end: null, type: 'THEORY', rawTitle: '' }, isNow: false };
    }
    return next ? { activity: next, isNow: false } : null;
}

/** «8 октября», с `withYear` — «8 октября 2026», на языке интерфейса. */
/** Сессия по графику, которая идёт на `today`, иначе ближайшая следующая: `{ start, end }` в ISO или null. Зеркало AcademicCalendar.examSession. */
export function examSession(calendar, today) {
    const iso = isoDate(today);
    return (calendar?.semesters || []).flatMap(s => s.activities || [])
        .filter(a => a.type === 'EXAM_SESSION' && a.end && a.end >= iso)
        .sort((a, b) => a.start.localeCompare(b.start))[0] || null;
}

export function dayMonth(date, withYear = false) {
    const text = `${date.getDate()} ${currentStrings().monthsGenitive[date.getMonth()]}`;
    return withYear ? `${text} ${date.getFullYear()}` : text;
}

/** Время «09:05». */
export function hhmm(date) {
    return `${String(date.getHours()).padStart(2, '0')}:${String(date.getMinutes()).padStart(2, '0')}`;
}

/** Локальная дата в виде «YYYY-MM-DD» — как `LocalDate.toString()`. */
export function isoDate(date) {
    return `${date.getFullYear()}-${String(date.getMonth() + 1).padStart(2, '0')}-${String(date.getDate()).padStart(2, '0')}`;
}

/**
 * Зеркало IcsExporter.exportEnd: конец теории по учебному графику, без него — конец
 * календарного полугодия (30 июня или 31 декабря), не раньше сегодня.
 */
export function exportEnd(today, calendar) {
    const iso = isoDate(today);
    const halfYear = today.getMonth() + 1 >= 7 ? new Date(today.getFullYear(), 11, 31) : new Date(today.getFullYear(), 5, 30);
    const theory = (calendar?.semesters || []).flatMap(s => s.activities || [])
        .filter(a => a.type === 'THEORY' && a.end && a.end >= iso)
        .sort((a, b) => a.start.localeCompare(b.start))[0];
    // Сегодня идёт семестр без интервалов: теория следующего семестра не продлевает
    // выгрузку, она кончается за день до его начала, но не позже полугодия: в январе сессия.
    if (calendar && inSemesterWithoutRanges(iso, calendar)) {
        const nextStart = semesterStarts(calendar).find(s => s > iso);
        if (nextStart && (!theory || theory.start >= nextStart)) {
            const d = dateFromIso(nextStart);
            d.setDate(d.getDate() - 1);
            return d < halfYear ? d : halfYear;
        }
    }
    if (theory) return dateFromIso(theory.end);
    return halfYear;
}

export function shouldShowLesson(lesson, weekType) {
    switch (lesson.frequency) {
        case 'WEEKLY': return true;
        case 'NUMERATOR':
        case 'NUMERATOR_MONTHLY':
            return weekType === 'NUMERATOR' || weekType === 'UNKNOWN';
        case 'DENOMINATOR':
        case 'DENOMINATOR_MONTHLY':
            return weekType === 'DENOMINATOR' || weekType === 'UNKNOWN';
        default: return true;
    }
}

/**
 * Возвращает описание статуса дня [date] на основе кэшированного
 * AcademicCalendar. Зеркалит `DayStatusResolver.resolve()` из :shared.
 *
 *   { kind: 'Regular' }
 *   { kind: 'Weekend' }
 *   { kind: 'Holiday', rangeText: 'DD.MM.YYYY [- DD.MM.YYYY]' }
 *   { kind: 'Vacation', rawTitle }
 *   { kind: 'Internship', rawTitle }
 *   { kind: 'ExamSession' }
 *   { kind: 'NotInSemester' }
 */
export function resolveDayStatus(date, calendar) {
    if (dayIndex(date) === 6) return { kind: 'Weekend' };
    if (!calendar) return { kind: 'Regular' };

    // Даты графика — «YYYY-MM-DD», как kotlinx-serialization пишет LocalDate:
    // такие строки сравниваются как даты.
    const iso = isoDate(date);
    const inRange = (start, end) => !!start && !!end && start <= iso && iso <= end;

    // Праздники имеют приоритет надо всем остальным.
    for (const h of calendar.holidays || []) {
        if (inRange(h.start, h.end)) {
            const text = h.start === h.end ? h.start : `${h.start} – ${h.end}`;
            return { kind: 'Holiday', rangeText: text };
        }
    }

    const activities = (calendar.semesters || [])
        .flatMap(s => s.activities || [])
        .filter(a => a.end != null);
    if (activities.length === 0) return { kind: 'Regular' };

    const match = activities.find(a => inRange(a.start, a.end || a.start));
    if (!match) {
        return inSemesterWithoutRanges(iso, calendar)
            ? { kind: 'Regular' }
            : { kind: 'NotInSemester' };
    }

    switch (match.type) {
        case 'EXAM_SESSION':           return { kind: 'ExamSession' };
        case 'VACATION':               return { kind: 'Vacation', rawTitle: match.rawTitle };
        case 'INTERNSHIP_PRODUCTION':
        case 'INTERNSHIP_ACADEMIC':    return { kind: 'Internship', rawTitle: match.rawTitle };
        case 'THEORY':
        case 'SEMESTER_START':
        case 'OTHER':
        default:                       return { kind: 'Regular' };
    }
}

/** Зеркало DayStatusResolver.semesterStarts: маркеры «Начало N-го семестра» и шапка графика, по возрастанию. */
function semesterStarts(calendar) {
    const activities = (calendar.semesters || []).flatMap(s => s.activities || []);
    return [...new Set([
        ...activities.filter(a => a.type === 'SEMESTER_START').map(a => a.start),
        calendar.meta?.semester1Start,
        calendar.meta?.semester2Start,
    ].filter(Boolean))].sort();
}

/**
 * Зеркалит `DayStatusResolver.inSemesterWithoutRanges()`: по части
 * специальностей МАДИ не выкладывает на семестр интервалов теории и
 * сессии — остаётся только маркер «Начало N-го семестра», а то и вовсе
 * одна дата начала в шапке графика. Расписание при этом уже опубликовано.
 * Такой семестр считается идущим от своего начала до начала следующего,
 * иначе он целиком выглядел бы как «вне семестра».
 */
function inSemesterWithoutRanges(iso, calendar) {
    const activities = (calendar.semesters || []).flatMap(s => s.activities || []);
    const starts = semesterStarts(calendar);
    const start = starts.filter(s => s <= iso).pop();
    if (start == null) return false;
    // У последнего семестра следующего начала нет, поэтому его край —
    // начало следующего учебного года: сам маркер конца не задаёт.
    const limit = starts.find(s => s > start) ?? plusYear(calendar.meta?.semester1Start || starts[0]);
    if (iso >= limit) return false;
    return !activities.some(a => a.end != null && a.start >= start && a.start < limit);
}

/** Та же дата годом позже. 29 февраля прижимаем к 28-му, как kotlinx-datetime. */
export function plusYear(iso) {
    return `${+iso.slice(0, 4) + 1}${iso.slice(4, 10)}`.replace(/-02-29$/, '-02-28');
}
