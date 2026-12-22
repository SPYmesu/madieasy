// node --experimental-detect-module --test webapp/tests/
import { test } from 'node:test';
import assert from 'node:assert/strict';

globalThis.location = { search: '' };
globalThis.localStorage = { getItem: () => null, setItem() {}, removeItem() {} };
globalThis.window = {};
const { applyPinRotation, isLessonPinned, findPin } = await import('../js/notes-pins.js');

const A = { time: '10:00', subject: 'A' };
const B = { time: '10:00', subject: 'B' };
const pin = (week, subject) => ({ dayOfWeekIso: 1, timeSlot: '10:00', weekStartEpochDays: week, pinnedSubject: subject });

test('пин этой недели важнее более раннего пина того же слота', () => {
    const pins = [pin(100, 'A'), pin(114, 'B')];
    assert.equal(findPin(pins, 114, 1, '10:00').pinnedSubject, 'B');
    assert.deepEqual(applyPinRotation([A, B], pins, 114, 1), [B]);
    assert.equal(isLessonPinned(B, [A, B], pins, 114, 1), true);
    assert.equal(isLessonPinned(A, [A, B], pins, 114, 1), false);
});

test('пин на неделю другого типа ведёт свою ротацию и не сбрасывается старым', () => {
    const pins = [pin(100, 'A'), pin(107, 'B')];
    assert.deepEqual(applyPinRotation([A, B], pins, 107, 1), [B]);
    // 121 – через две недели после 107: ротация пина B, а не «обе пары» от пина 100
    assert.deepEqual(applyPinRotation([A, B], pins, 121, 1), [A]);
    assert.deepEqual(applyPinRotation([A, B], pins, 100, 1), [A]);
});

test('без пина этой недели берётся якорь – первый пин слота', () => {
    const pins = [pin(100, 'A')];
    assert.equal(findPin(pins, 114, 1, '10:00'), pins[0]);
    // 14 дней = 2 недели = одна ротация: A -> B
    assert.deepEqual(applyPinRotation([A, B], pins, 114, 1), [B]);
});

test('пин живёт весь семестр: через две недели чередование ещё работает', async () => {
    const { pinLesson, pinsAtom, pinsFor } = await import('../js/notes-pins.js');
    const { epochDays, startOfWeek, madiNow } = await import('../js/dateutil.js');
    const week = epochDays(startOfWeek(madiNow()));
    const put = (w, slot) => pinLesson({
        weekStartEpochDays: w, dayOfWeekIso: 1, timeSlot: slot, pinnedSubject: 'A', owner: 'g:1',
    });
    pinsAtom.set([]);
    await put(week - 14, '10:00');
    await put(week - 27 * 7, '08:15');
    await put(week, '12:00');
    assert.deepEqual(pinsFor('g:1').map(p => p.timeSlot), ['10:00', '12:00']);
    assert.deepEqual(applyPinRotation([A, B], pinsFor('g:1'), week, 1), [B]);
});

test('открепить снимает и прежние пины слота на недели того же типа', async () => {
    const { unpinLesson, pinsAtom, pinsFor } = await import('../js/notes-pins.js');
    pinsAtom.set([pin(100, 'A'), pin(107, 'B'), pin(114, 'B')].map(p => ({ ...p, owner: 'g:1' })));
    await unpinLesson(114, 1, '10:00', 'g:1');
    assert.deepEqual(pinsFor('g:1').map(p => p.weekStartEpochDays), [107]);
});

test('новый id группы забирает её заметки, события и пины', async () => {
    const m = await import('../js/notes-pins.js');
    await m.bootNotesPins();
    m.notesAtom.set([{ owner: 'g:1', subject: 'A' }, { owner: 'g:2', subject: 'B' }]);
    m.eventsAtom.set([{ owner: 'g:1', id: 1 }]);
    m.pinsAtom.set([{ ...pin(100, 'A'), owner: 'g:1' }]);
    await m.moveOwner('g:1', 'g:9');
    assert.deepEqual(m.notesAtom.get().map(n => n.owner), ['g:9', 'g:2']);
    assert.deepEqual([...m.eventsAtom.get(), ...m.pinsAtom.get()].map(x => x.owner), ['g:9', 'g:9']);
});
