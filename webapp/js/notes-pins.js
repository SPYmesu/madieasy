/**
 * Хранилище заметок и пинов. Зеркалит NoteRepository.kt и
 * PinRepository.kt из :shared. Под капотом — Telegram CloudStorage с
 * фолбэком в localStorage (см. cache.js).
 */
import { store } from './cache.js';
import { atom } from './state.js';
import { epochDays, startOfWeek, isoDayNumber, isoDate, madiNow } from './dateutil.js';

const NOTES_KEY = 'app.lessonNotes';
const PINS_KEY  = 'app.lessonPins';
const EVENTS_KEY = 'app.dayEvents';
// Переносы на новый id группы за последний месяц: [{ from, to, at }].
const MOVES_KEY = 'app.ownerMoves';

// Реактивные атомы — на них подписан экран расписания, чтобы при
// добавлении/удалении заметки или пина перерисовка случалась сама.
export const notesAtom = atom([]);
export const pinsAtom  = atom([]);
export const eventsAtom = atom([]);

let booting = null;

/** Загружает один раз; повторный вызов ждёт ту же загрузку. */
export function bootNotesPins() {
    return booting ??= (async () => {
        notesAtom.set(await store.getJson(NOTES_KEY, []) || []);
        pinsAtom.set(pruneOldPins(await store.getJson(PINS_KEY, []) || []));
        eventsAtom.set(await store.getJson(EVENTS_KEY, []) || []);
        // Перенос прошлых сессий, который не закончился или проиграл облаку.
        await runMoves();
    })();
}

/**
 * Ключ владельца заметок — зеркало `ScheduleSubject.noteOwner`: без него
 * заметка одной группы всплывала у любой другой.
 */
export function noteOwner(subject) {
    if (!subject) return '';
    if (subject.kind === 'group') return `g:${subject.id}`;
    if (subject.kind === 'extramural') return `z:${subject.name}`;
    return subject.fullTimeId != null ? `t:${subject.fullTimeId}` : `tz:${subject.extramuralKey}`;
}

// owner и date в старых заметках нет: пустой owner — заметка до привязки к
// группе, пустая date — «каждую неделю».
const sameSlot = (a, b) => (a.owner || '') === (b.owner || '') && a.subject === b.subject
    && a.dayOfWeek === b.dayOfWeek && (a.date || '') === (b.date || '');

async function setNotes(list) {
    notesAtom.set(list);
    await store.setJson(NOTES_KEY, list);
}

/** Кладёт `note` вместо `replacing` (её могли перевести из «каждую неделю» в разовую). */
export async function saveNote(note, replacing) {
    const at = stamp();
    await bootNotesPins();
    const saved = moved({ ...note, at });
    const old = replacing && moved({ ...replacing, at });
    const list = (notesAtom.get() || []).filter(n => !sameSlot(n, saved) && !(old && sameSlot(n, old)));
    await setNotes([...list, saved]);
}

export async function deleteNote(note) {
    const at = stamp();
    await bootNotesPins();
    const old = moved({ ...note, at });
    await setNotes((notesAtom.get() || []).filter(n => !sameSlot(n, old)));
}

/** Заметки без владельца — из версий до привязки к группе — отдаёт `owner`. */
export async function claimLegacyNotes(owner) {
    const list = notesAtom.get() || [];
    if (!owner || !list.some(n => !n.owner)) return;
    const at = stamp();
    await setNotes(list.map(n => n.owner ? n : { ...n, owner, at }));
}

/** Группа получила новый id: её заметки, события и пины переходят к нему. */
export async function moveOwner(from, to) {
    // Пометка – до смены выбора: закроют страницу посередине, перенос закончит следующий запуск.
    const known = recentMoves().filter(m => m.from !== from || m.to !== to);
    setMoves([...known, { from, to, at: stamp() }]);
    await bootNotesPins();
    await runMoves();
}

// Переносы, не поместившиеся в localStorage: до конца сессии действуют отсюда.
let unsavedMoves = null;

const recentMoves = () => (unsavedMoves ?? store.getMark(MOVES_KEY) ?? []).filter(m => Date.now() - m.at < 30 * 86_400_000);

function setMoves(moves) {
    store.setMark(MOVES_KEY, moves);
    unsavedMoves = JSON.stringify(store.getMark(MOVES_KEY)) === JSON.stringify(moves) ? null : moves;
}

/**
 * Время записи (`at`): позже всех прежних переносов, даже если часы отстали. Брать до ожиданий –
 * перенос, начатый позже, касается и этой записи.
 */
const stamp = () => Math.max(Date.now(), ...recentMoves().map(m => m.at + 1));

/**
 * Запись с владельцем после переносов. Сделанное под прежним id позже переноса – уже записи
 * другой группы, которой его выдали. У записей прежних версий времени нет, они старше переноса.
 */
const moved = x => ({
    ...x, owner: recentMoves().reduce((owner, m) => (owner === m.from && (x.at || 0) <= m.at ? m.to : owner), x.owner),
});

/**
 * Переносы применяются на каждом старте месяц подряд, а не до первого успеха: запись могла не
 * поместиться, а перенесённый без связи список – уступить облачному, где владелец ещё прежний.
 * Переносить нечего – ничего не пишем.
 */
async function runMoves() {
    // Сначала все атомы, потом запись: экран не ждёт облака.
    const saves = [];
    for (const [key, atom] of [[NOTES_KEY, notesAtom], [EVENTS_KEY, eventsAtom], [PINS_KEY, pinsAtom]]) {
        const before = atom.get() || [];
        const list = before.map(moved);
        if (list.every((x, i) => x.owner === before[i].owner)) continue;
        atom.set(list);
        saves.push(store.setJson(key, list));
    }
    await Promise.all(saves);
}

/**
 * Та же группа под новым id (МАДИ заводит их заново каждый год) – записи идут за ней.
 * `group` – только из списка групп: id из ссылки может быть прошлогодним. false – переносы не
 * поместились в localStorage и действуют только до закрытия страницы.
 */
export function followGroup(before, group) {
    if (before?.kind === 'group' && before.name === group.name && before.id !== group.id) {
        moveOwner(`g:${before.id}`, `g:${group.id}`).catch(() => {});
    }
    return !unsavedMoves;
}

/** Заметка к паре в день `date` — зеркало `noteFor`: разовая важнее еженедельной. */
export function findNote(owner, subject, date) {
    const iso = isoDate(date);
    const matches = (notesAtom.get() || []).filter(n => (n.owner || '') === owner && n.subject === subject
        && n.dayOfWeek === isoDayNumber(date) && (!n.date || n.date === iso));
    return matches.find(n => n.date) || matches[0] || null;
}

/**
 * Свои события дня `date` в расписании `owner` по времени — зеркало
 * `eventsFor` из DayEvent.kt. Событие: { id, owner, date, time 'HH:MM', text, room }.
 */
export function eventsFor(owner, date) {
    const iso = isoDate(date);
    return (eventsAtom.get() || []).filter(e => e.owner === owner && e.date === iso)
        .sort((a, b) => a.time.localeCompare(b.time));
}

/** Минуты от начала суток для `event.time`; `null`, если не разобралось. */
export function eventStartMinutes(event) {
    const m = /^(\d{1,2}):(\d{2})$/.exec(event.time || '');
    if (!m || +m[1] > 23 || +m[2] > 59) return null;
    return +m[1] * 60 + +m[2];
}

async function setEvents(list) {
    eventsAtom.set(list);
    await store.setJson(EVENTS_KEY, list);
}

/** Новое событие или правка прежнего с тем же `id`. */
export async function saveEvent(event) {
    const at = stamp();
    await bootNotesPins();
    const list = eventsAtom.get() || [];
    // Пока диалог открыт, группа могла получить новый id: владелец – тот, что записан сейчас.
    const owner = list.find(e => e.id === event.id)?.owner ?? moved({ ...event, at }).owner;
    await setEvents([...list.filter(e => e.id !== event.id), { ...event, owner, at }]);
}

export async function deleteEvent(event) {
    await bootNotesPins();
    await setEvents((eventsAtom.get() || []).filter(e => e.id !== event.id));
}

// Пин принадлежит расписанию, как заметка (`noteOwner`): иначе после смены
// группы он закреплял чужие пары в том же дне и слоте. Пустой owner — пин
// до привязки.
const samePin = (p, weekStartEpochDays, dayOfWeekIso, timeSlot, owner) =>
    p.weekStartEpochDays === weekStartEpochDays && p.dayOfWeekIso === dayOfWeekIso
    && p.timeSlot === timeSlot && (p.owner || '') === owner;

/** Пины расписания `owner` — зеркало фильтра в ScheduleViewModel.lessonPins. */
export function pinsFor(owner) {
    return (pinsAtom.get() || []).filter(p => (p.owner || '') === owner);
}

/** Закрепляет пару на конкретной (неделя, день, временной слот) в расписании `owner`. */
export async function pinLesson({ weekStartEpochDays, dayOfWeekIso, timeSlot, pinnedSubject, owner }) {
    const at = stamp();
    await bootNotesPins();
    const pin = moved({ weekStartEpochDays, dayOfWeekIso, timeSlot, pinnedSubject, owner, at });
    const list = (pinsAtom.get() || []).filter(p => !samePin(p, weekStartEpochDays, dayOfWeekIso, timeSlot, pin.owner));
    list.push(pin);
    const pruned = pruneOldPins(list);
    pinsAtom.set(pruned);
    await store.setJson(PINS_KEY, pruned);
}

export async function unpinLesson(weekStartEpochDays, dayOfWeekIso, timeSlot, openedFor) {
    const at = stamp();
    await bootNotesPins();
    const { owner } = moved({ owner: openedFor, at });
    // Вместе с прежними пинами слота на недели того же типа: иначе следующий из них сразу его займёт.
    const list = (pinsAtom.get() || []).filter(p => !(p.dayOfWeekIso === dayOfWeekIso && p.timeSlot === timeSlot
        && (p.owner || '') === owner && ((p.weekStartEpochDays - weekStartEpochDays) / 7) % 2 === 0));
    pinsAtom.set(list);
    await store.setJson(PINS_KEY, list);
}

/** Пины без владельца — из версий до привязки — отдаёт `owner`, как claimLegacyNotes. */
export async function claimLegacyPins(owner) {
    const list = pinsAtom.get() || [];
    if (!owner || !list.some(p => !p.owner)) return;
    const at = stamp();
    const claimed = list.map(p => p.owner ? p : { ...p, owner, at });
    pinsAtom.set(claimed);
    await store.setJson(PINS_KEY, claimed);
}

function pruneOldPins(pins) {
    const cutoff = pinCutoff(madiNow());
    return pins.filter(p => p.weekStartEpochDays >= cutoff);
}

/**
 * Зеркало pinCutoff из PinRepository.kt: первая неделя, пины с которой ещё нужны. От пина
 * весь семестр идёт чередование (findPin), а в новом семестре слот занимают другие пары.
 * Прошлая неделя остаётся всегда, даже на стыке семестров.
 */
export function pinCutoff(today) {
    const month = today.getMonth() + 1;
    const start = month >= 2 && month <= 8
        ? new Date(today.getFullYear(), 1, 1)
        : new Date(today.getFullYear() - (month === 1 ? 1 : 0), 8, 1);
    return Math.min(epochDays(startOfWeek(start)), epochDays(startOfWeek(today)) - 7);
}

/**
 * Если на временной слот висит несколько пар (например, «1 раз в
 * месяц»), возвращает ту пару, которую надо показать на этой неделе.
 * Алгоритм — точная копия `applyPins()` / `isLessonPinned()` из
 * мобильного ScheduleScreen.kt.
 *
 * Пин слота – последний из поставленных на неделю того же типа (чётная
 * разница недель) не позже этой, иначе любой того же типа. Пины разных недель
 * живут рядом (samePin): у числителя и знаменателя своя ротация, а более
 * свежий пин перебивает старый.
 */
export function findPin(pins, weekStartEpochDays, dayOfWeekIso, timeSlot) {
    const same = pins.filter(p => p.dayOfWeekIso === dayOfWeekIso && p.timeSlot === timeSlot
        && ((weekStartEpochDays - p.weekStartEpochDays) / 7) % 2 === 0);
    const past = same.filter(p => p.weekStartEpochDays <= weekStartEpochDays);
    return past.reduce((a, p) => (!a || p.weekStartEpochDays > a.weekStartEpochDays ? p : a), null) || same[0];
}

export function applyPinRotation(lessons, pins, weekStartEpochDays, dayOfWeekIso) {
    const byTime = new Map();
    for (const l of lessons) {
        if (!byTime.has(l.time)) byTime.set(l.time, []);
        byTime.get(l.time).push(l);
    }
    const out = [];
    for (const [timeSlot, group] of byTime) {
        if (group.length <= 1) { out.push(...group); continue; }
        const pin = findPin(pins, weekStartEpochDays, dayOfWeekIso, timeSlot);
        if (!pin) { out.push(...group); continue; }
        const weeksDiff = Math.floor((weekStartEpochDays - pin.weekStartEpochDays) / 7);
        if (weeksDiff % 2 !== 0) { out.push(...group); continue; }
        const pinnedIdx = group.findIndex(l => l.subject === pin.pinnedSubject);
        if (pinnedIdx < 0) { out.push(...group); continue; }
        const sameTypeOffset = Math.floor(weeksDiff / 2);
        const n = group.length;
        const targetIdx = ((pinnedIdx + sameTypeOffset) % n + n) % n;
        out.push(group[targetIdx]);
    }
    return out;
}

export function isLessonPinned(lesson, allAtTime, pins, weekStartEpochDays, dayOfWeekIso) {
    if (allAtTime.length <= 1) return false;
    const pin = findPin(pins, weekStartEpochDays, dayOfWeekIso, lesson.time);
    if (!pin) return false;
    const weeksDiff = Math.floor((weekStartEpochDays - pin.weekStartEpochDays) / 7);
    if (weeksDiff % 2 !== 0) return false;
    const pinnedIdx = allAtTime.findIndex(l => l.subject === pin.pinnedSubject);
    if (pinnedIdx < 0) return false;
    const sameTypeOffset = Math.floor(weeksDiff / 2);
    const n = allAtTime.length;
    const targetIdx = ((pinnedIdx + sameTypeOffset) % n + n) % n;
    return allAtTime[targetIdx].subject === lesson.subject;
}
