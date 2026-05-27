/**
 * JS-порт YearTransitionDetector.kt + GroupNameParser.kt из мобилки.
 *
 * Понимает, закончился ли уже учебный год по кэшированному календарю
 * (последняя учебная активность в прошлом), и предлагает пользователю
 * перейти на ту же группу следующего курса. Если такой группы нет —
 * поздравляет с выпуском.
 */
import { store } from './cache.js';

const SEEN_KEY = 'app.yearTransitionSeen';

export async function getSeenYear() {
    return await store.get(SEEN_KEY);
}

export async function markSeenYear(year) {
    if (year) await store.set(SEEN_KEY, year);
}

/**
 * @returns {null | { kind: 'NextCourse', currentGroup, nextGroup, year }
 *               | { kind: 'Graduation', currentGroup, year }}
 */
export function detectYearTransition({ today, currentGroup, calendar, allGroups, lastSeenYear }) {
    if (!currentGroup || !calendar) return null;
    const year = calendar.meta?.year || '';
    if (year && year === lastSeenYear) return null;

    const activities = (calendar.semesters || []).flatMap(s => s.activities || [])
        .filter(a => a.type !== 'VACATION' && a.type !== 'SEMESTER_START');
    if (activities.length === 0) return null;

    const ends = activities.map(a => isoEpoch(a.end || a.start)).filter(x => x != null);
    if (ends.length === 0) return null;
    const lastStudyEndEpoch = Math.max(...ends);
    if (todayEpoch(today) <= lastStudyEndEpoch) return null;

    const info = parseGroupName(currentGroup.name);
    if (!info) return null;
    const nextName = currentGroup.name.replace(new RegExp(`^${info.course}`), String(info.course + 1));
    const nextGroup = (allGroups || []).find(g => g.name === nextName);

    if (nextGroup) return { kind: 'NextCourse', currentGroup, nextGroup, year };
    return { kind: 'Graduation', currentGroup, year };
}

function todayEpoch(d) { return Date.UTC(d.getFullYear(), d.getMonth(), d.getDate()); }
function isoEpoch(iso) {
    if (!iso) return null;
    const m = String(iso).match(/^(\d{4})-(\d{2})-(\d{2})/);
    if (!m) return null;
    return Date.UTC(+m[1], +m[2] - 1, +m[3]);
}

// ---- GroupNameParser ----

/**
 * Зеркало GroupNameParser.parse() — разбирает имена групп вроде
 * «1бИТСн3», «1ВбАСУн», «3А1», «1мАТО»:
 *   - первые цифры — номер курса;
 *   - буква «В» (если есть) — вечерняя форма;
 *   - первая буква уровня: «б»/«п» — бакалавр, «м» — магистр,
 *     заглавная — специалитет;
 *   - всё, что между уровнем и хвостовыми цифрами, — код специальности.
 */
export function parseGroupName(name) {
    const trimmed = (name || '').trim();
    if (!trimmed) return null;

    const m = trimmed.match(/^(\d+)/);
    if (!m) return null;
    const course = parseInt(m[1], 10);
    if (!Number.isFinite(course)) return null;
    let rest = trimmed.slice(m[0].length).trimStart();

    const isEvening = rest.startsWith('В');
    if (isEvening) rest = rest.slice(1).trimStart();
    if (!rest) return null;

    const first = rest[0];
    const level = (first === 'б' || first === 'п') ? 'BACHELOR'
                : first === 'м' ? 'MASTER'
                : 'SPECIALIST';

    const code = rest
        .replace(/\s*\d*\s*$/, '')
        .replace(/\s+/g, '');
    if (!code) return null;

    return { course, form: isEvening ? 'EVENING' : 'DAY', level, specialtyCode: code };
}

/**
 * Зеркало `GroupNameParser.extractSpecialtyCode()` — достаёт код
 * специальности из строки селектора вида
 * «Ст. 3++ - бИТСн - Информационные системы и технологии … (090302н)».
 */
export function extractSpecialtyCode(specialtyDisplay) {
    if (!specialtyDisplay) return null;
    const parts = String(specialtyDisplay).split(' - ');
    if (parts.length < 2) return null;
    const code = parts[1].trim();
    return code || null;
}

// Числовые id уровней образования — те же значения, что и в Kotlin-енаме
// EducationLevel из :shared.
export const LEVEL_ID = { BACHELOR: 2, SPECIALIST: 5, MASTER: 8, SECONDARY: 3 };
export const FORM_ID  = { DAY: 1, EVENING: 2 };
