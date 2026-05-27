/**
 * Хранилище заметок и пинов. Зеркалит NoteRepository.kt и
 * PinRepository.kt из :shared. Под капотом — Telegram CloudStorage с
 * фолбэком в localStorage (см. cache.js).
 */
import { store } from './cache.js';
import { atom } from './state.js';
import { epochDays, startOfWeek, isoDayNumber } from './dateutil.js';

const NOTES_KEY = 'app.lessonNotes';
const PINS_KEY  = 'app.lessonPins';

// Реактивные атомы — на них подписан экран расписания, чтобы при
// добавлении/удалении заметки или пина перерисовка случалась сама.
export const notesAtom = atom([]);
export const pinsAtom  = atom([]);

let booted = false;

export async function bootNotesPins() {
    if (booted) return;
    booted = true;
    notesAtom.set(await store.getJson(NOTES_KEY, []) || []);
    pinsAtom.set(await pruneOldPins(await store.getJson(PINS_KEY, []) || []));
}

// ---- Notes ----

/** Сохраняет заметку, ключ — (предмет, дeyOfWeekIso). Перезаписывает существующую. */
export async function saveNote(subject, dayOfWeekIso, text) {
    const list = (notesAtom.get() || []).filter(n => !(n.subject === subject && n.dayOfWeek === dayOfWeekIso));
    list.push({ subject, dayOfWeek: dayOfWeekIso, text, updatedAt: Date.now() });
    notesAtom.set(list);
    await store.setJson(NOTES_KEY, list);
}

export async function deleteNote(subject, dayOfWeekIso) {
    const list = (notesAtom.get() || []).filter(n => !(n.subject === subject && n.dayOfWeek === dayOfWeekIso));
    notesAtom.set(list);
    await store.setJson(NOTES_KEY, list);
}

export function findNote(subject, dayOfWeekIso) {
    return (notesAtom.get() || []).find(n => n.subject === subject && n.dayOfWeek === dayOfWeekIso) || null;
}

// ---- Pins ----

/** Закрепляет пару на конкретной (неделя, день, временной слот). */
export async function pinLesson({ weekStartEpochDays, dayOfWeekIso, timeSlot, pinnedSubject }) {
    const list = (pinsAtom.get() || []).filter(p =>
        !(p.weekStartEpochDays === weekStartEpochDays
          && p.dayOfWeekIso === dayOfWeekIso
          && p.timeSlot === timeSlot));
    list.push({ weekStartEpochDays, dayOfWeekIso, timeSlot, pinnedSubject });
    const pruned = await pruneOldPins(list);
    pinsAtom.set(pruned);
    await store.setJson(PINS_KEY, pruned);
}

export async function unpinLesson(weekStartEpochDays, dayOfWeekIso, timeSlot) {
    const list = (pinsAtom.get() || []).filter(p =>
        !(p.weekStartEpochDays === weekStartEpochDays
          && p.dayOfWeekIso === dayOfWeekIso
          && p.timeSlot === timeSlot));
    pinsAtom.set(list);
    await store.setJson(PINS_KEY, list);
}

async function pruneOldPins(pins) {
    // Выкидываем пины старше «текущая неделя минус 7 дней», чтобы не
    // захламлять CloudStorage старыми записями.
    const todayMonday = startOfWeek(new Date());
    const cutoff = epochDays(todayMonday) - 7;
    return pins.filter(p => p.weekStartEpochDays >= cutoff);
}

// ---- Pin rotation ----

/**
 * Если на временной слот висит несколько пар (например, «1 раз в
 * месяц»), возвращает ту пару, которую надо показать на этой неделе.
 * Алгоритм — точная копия `applyPins()` / `isLessonPinned()` из
 * мобильного ScheduleScreen.kt.
 */
export function applyPinRotation(lessons, pins, weekStartEpochDays, dayOfWeekIso) {
    const byTime = new Map();
    for (const l of lessons) {
        if (!byTime.has(l.time)) byTime.set(l.time, []);
        byTime.get(l.time).push(l);
    }
    const out = [];
    for (const [timeSlot, group] of byTime) {
        if (group.length <= 1) { out.push(...group); continue; }
        const pin = pins.find(p => p.dayOfWeekIso === dayOfWeekIso && p.timeSlot === timeSlot);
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
    const pin = pins.find(p => p.dayOfWeekIso === dayOfWeekIso && p.timeSlot === lesson.time);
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

export { isoDayNumber };
