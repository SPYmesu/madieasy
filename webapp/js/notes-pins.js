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
// Прежние ключи владельцев → нынешние, см. rememberSubject.
const OWNERS_KEY = 'app.recordOwners';

// Реактивные атомы — на них подписан экран расписания, чтобы при
// добавлении/удалении заметки или пина перерисовка случалась сама.
export const notesAtom = atom([]);
export const pinsAtom  = atom([]);
export const eventsAtom = atom([]);
const LISTS = [[NOTES_KEY, notesAtom], [EVENTS_KEY, eventsAtom], [PINS_KEY, pinsAtom]];
// Правки, которых нет в копии на устройстве: ключ → [Map: запись → { before, after }]. Следующая запись начинает с них.
const unsaved = new Map(LISTS.map(([key]) => [key, []]));

let booting = null;

/** Загружает один раз; повторный вызов ждёт ту же загрузку. */
export function bootNotesPins() {
    return booting ??= (async () => {
        notesAtom.set(await store.getJson(NOTES_KEY, []) || []);
        pinsAtom.set(pruneOldPins(await store.getJson(PINS_KEY, []) || []));
        eventsAtom.set(await store.getJson(EVENTS_KEY, []) || []);
        for (const [key, atom] of LISTS) store.watchJson(key, list => atom.set(withUnsaved(key, list || [])));
        await renameOwners();
    })();
}

/** Сохранённый список как для экрана: нынешние владельцы, без старых пинов, с незаписанными правками. */
function withUnsaved(key, saved) {
    let list = saved.map(renamed);
    if (key === PINS_KEY) list = pruneOldPins(list);
    for (const edits of unsaved.get(key)) {
        for (const [id, { before, after }] of edits) {
            // Запись с тех пор сменили, хоть бы и в другой вкладке, – та правка новее, и насовсем:
            // вернут прежнее значение – эта не должна ожить.
            if (JSON.stringify(list.filter(x => recordId(x) === id)) !== JSON.stringify(before)) {
                edits.delete(id);
                continue;
            }
            list = [...list.filter(x => recordId(x) !== id), ...after];
        }
    }
    return list;
}

/** Что считается одной записью: у события – id, у заметки и пина – место в расписании. */
const recordId = x => JSON.stringify(x.id !== undefined ? [x.id]
    : [x.owner || '', x.subject, x.dayOfWeek, x.date || '', x.weekStartEpochDays, x.dayOfWeekIso, x.timeSlot]);

/** Какие записи и как изменились между списками. На одном месте их бывает и несколько: сошлись прежние владельцы. */
function changes(before, after) {
    const edits = new Map();
    for (const id of new Set([...before, ...after].map(recordId))) {
        const [was, now] = [before, after].map(list => list.filter(x => recordId(x) === id));
        if (JSON.stringify(was) !== JSON.stringify(now)) edits.set(id, { before: was, after: now });
    }
    return edits;
}

/**
 * Правит список: на экране – сразу, в хранилище – поверх последней сохранённой версии, иначе
 * пропала бы запись, сделанная в другой вкладке.
 */
async function edit(key, atom, change) {
    const shown = atom.get() || [];
    atom.set(change(shown));
    let applied = [];
    const forget = () => unsaved.set(key, unsaved.get(key).filter(edits => !applied.includes(edits)));
    const stored = await store.updateJson(key, saved => {
        // Копии на устройстве нет – остаётся то, что на экране.
        const base = saved ? withUnsaved(key, saved) : shown;
        const list = saved ? change(base) : atom.get();
        // Сразу, а не после неудачи: пока ждём облако, следующая правка не должна потерять эту.
        applied = [...unsaved.get(key), changes(base, list)];
        unsaved.set(key, applied);
        if (JSON.stringify(list) !== JSON.stringify(atom.get())) atom.set(list);
        return list;
    // Легла на устройство – дальше решает его копия: повтор вернул бы удалённое другой вкладкой.
    }, placed => { if (placed) forget(); });
    if (stored !== false) forget();
}

/**
 * Ключ владельца заметок, пинов и событий. Очная группа – по имени, а не по id, как в
 * `ScheduleSubject.noteOwner`: id МАДИ каждый год меняет и отдаёт прежний другой группе. Приложение
 * переносит записи вместе с выбором одной транзакцией, а здесь списки лежат в облаке порознь.
 * null – имя группы ещё не проверено справочником (`#<id>`): записывать не к кому.
 */
export function noteOwner(subject) {
    if (!subject) return '';
    if (subject.kind === 'group') return /^(#|$)/.test(subject.name || '') ? null : `g:${subject.name}`;
    if (subject.kind === 'extramural') return `z:${subject.name}`;
    return subject.fullTimeId != null ? `t:${subject.fullTimeId}` : `tz:${subject.extramuralKey}`;
}

let owners = null;
const knownOwners = () => owners ??= store.getMark(OWNERS_KEY) || {};
const ownerNow = owner => knownOwners()[owner || ''] ?? owner;
const renamed = x => ({ ...x, owner: ownerNow(x.owner) });

/**
 * Запоминает, чьи записи лежат под прежними ключами: `g:<id>` – из версий, где владельцем был id,
 * пустой – из версий до привязки. Новых записей под ними не бывает, поэтому они достаются тому,
 * кого выбрали первым, даже если id потом отдали другой группе.
 */
export function rememberSubject(subject) {
    const owner = noteOwner(subject);
    if (!owner) return;
    owners = {
        '': owner, ...(subject.kind === 'group' && { [`g:${subject.id}`]: owner }),
        ...knownOwners(), ...store.getMark(OWNERS_KEY),
    };
    store.setMark(OWNERS_KEY, owners);
    if (booting) booting.then(renameOwners).catch(() => {});
}

/**
 * Записи под прежними ключами получают нынешний. На каждом старте, а не один раз: список мог не
 * записаться или уступить облачному, где ключи ещё прежние. Менять нечего – ничего не пишем.
 */
async function renameOwners() {
    // Сначала все атомы, потом запись: экран не ждёт облака.
    const saves = [];
    for (const [key, atom] of LISTS) {
        if ((atom.get() || []).every(x => ownerNow(x.owner) === x.owner)) continue;
        saves.push(edit(key, atom, list => list.map(renamed)));
    }
    await Promise.all(saves);
}

// owner и date в старых заметках нет: пустой owner — заметка до привязки к
// группе, пустая date — «каждую неделю».
const sameSlot = (a, b) => (a.owner || '') === (b.owner || '') && a.subject === b.subject
    && a.dayOfWeek === b.dayOfWeek && (a.date || '') === (b.date || '');

/** Кладёт `note` вместо `replacing` (её могли перевести из «каждую неделю» в разовую). */
export async function saveNote(note, replacing) {
    await bootNotesPins();
    const saved = renamed(note);
    const old = replacing && renamed(replacing);
    await edit(NOTES_KEY, notesAtom,
        list => [...list.filter(n => !sameSlot(n, saved) && !(old && sameSlot(n, old))), saved]);
}

export async function deleteNote(note) {
    await bootNotesPins();
    const old = renamed(note);
    await edit(NOTES_KEY, notesAtom, list => list.filter(n => !sameSlot(n, old)));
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

/** Новое событие или правка прежнего с тем же `id`. */
export async function saveEvent(event) {
    await bootNotesPins();
    await edit(EVENTS_KEY, eventsAtom, list => [...list.filter(e => e.id !== event.id), renamed(event)]);
}

export async function deleteEvent(event) {
    await bootNotesPins();
    await edit(EVENTS_KEY, eventsAtom, list => list.filter(e => e.id !== event.id));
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
    await bootNotesPins();
    const pin = renamed({ weekStartEpochDays, dayOfWeekIso, timeSlot, pinnedSubject, owner });
    await edit(PINS_KEY, pinsAtom, list => pruneOldPins(
        [...list.filter(p => !samePin(p, weekStartEpochDays, dayOfWeekIso, timeSlot, pin.owner)), pin]));
}

export async function unpinLesson(weekStartEpochDays, dayOfWeekIso, timeSlot, openedFor) {
    await bootNotesPins();
    const owner = ownerNow(openedFor);
    // Вместе с прежними пинами слота на недели того же типа: иначе следующий из них сразу его займёт.
    await edit(PINS_KEY, pinsAtom, list => list.filter(p => !(p.dayOfWeekIso === dayOfWeekIso && p.timeSlot === timeSlot
        && (p.owner || '') === owner && ((p.weekStartEpochDays - weekStartEpochDays) / 7) % 2 === 0)));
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
