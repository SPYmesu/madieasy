/**
 * Хелперы для работы с датами. Зеркалят логику из shared/Schedule.kt
 * и ScheduleScreen.kt из мобилки — важно, чтобы расписание на двух
 * платформах считалось одинаково.
 */

export function todayLocal() {
    const d = new Date();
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

/** Форматирует дату как «01.09.2025». */
export function formatDateDot(date) {
    const dd = String(date.getDate()).padStart(2, '0');
    const mm = String(date.getMonth() + 1).padStart(2, '0');
    return `${dd}.${mm}.${date.getFullYear()}`;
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
        return h * 60 + m;
    };
    const s = toMin(parts[0]);
    const e = toMin(parts[1]);
    if (s == null || e == null) return null;
    return { start: s, end: e };
}

export function currentMinutes() {
    const d = new Date();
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

    // Праздники имеют приоритет надо всем остальным.
    for (const h of calendar.holidays || []) {
        if (isDateInRange(date, h.start, h.end)) {
            const text = h.start === h.end ? h.start : `${h.start} – ${h.end}`;
            return { kind: 'Holiday', rangeText: text };
        }
    }

    const activities = (calendar.semesters || [])
        .flatMap(s => s.activities || [])
        .filter(a => a.end != null);
    if (activities.length === 0) return { kind: 'Regular' };

    const match = activities.find(a => isDateInRange(date, a.start, a.end || a.start));
    if (!match) return { kind: 'NotInSemester' };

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

function isDateInRange(date, startIso, endIso) {
    const d = isoToDate(date);
    const s = parseIso(startIso);
    const e = parseIso(endIso);
    if (!s || !e) return false;
    return d >= s && d <= e;
}

function parseIso(iso) {
    if (!iso) return null;
    // Принимаем «YYYY-MM-DD» — это формат, в который
    // kotlinx-serialization сериализует LocalDate по умолчанию.
    const m = String(iso).match(/^(\d{4})-(\d{2})-(\d{2})/);
    if (!m) return null;
    return Date.UTC(+m[1], +m[2] - 1, +m[3]);
}

function isoToDate(date) {
    return Date.UTC(date.getFullYear(), date.getMonth(), date.getDate());
}
