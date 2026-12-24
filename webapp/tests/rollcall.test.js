// node --experimental-detect-module --test webapp/tests/
import { test } from 'node:test';
import assert from 'node:assert/strict';

globalThis.location = { search: '' };
globalThis.localStorage = { getItem: () => null, setItem() {}, removeItem() {} };
globalThis.window = {};
const { lessonRollcall, chatOfSubject, rollcallAvailable, loadRollcallChats, bootRollcallChats } = await import('../js/rollcall.js');

const today = new Date(2026, 9, 12);
const lesson = { time: '12:20 - 13:50', subject: 'Физика' };
const at = (h, m) => h * 60 + m;

test('кнопка есть у идущей и прошедшей пары, у будущей – нет', () => {
    assert.equal(lessonRollcall([], lesson, today, today, at(12, 19)), null);
    assert.deepEqual(lessonRollcall([], lesson, today, today, at(12, 20)), { start: true });
    assert.deepEqual(lessonRollcall([], lesson, today, today, at(18, 0)), { start: true });
    assert.deepEqual(lessonRollcall([], lesson, new Date(2026, 9, 9), today, at(8, 0)), { start: true });
    assert.equal(lessonRollcall([], lesson, new Date(2026, 9, 13), today, at(23, 0)), null);
    assert.deepEqual(lessonRollcall([], { ...lesson, time: '16:00' }, today, today, at(16, 5)), { start: true });
    assert.equal(lessonRollcall([], { ...lesson, time: '' }, new Date(2026, 9, 9), today, at(8, 0)), null);
});

test('проведённая перекличка находится только у своей пары', () => {
    const done = { id: 1, lesson: { date: '2026-10-12', ...lesson } };
    const manual = { id: 2, lesson: null };
    assert.deepEqual(lessonRollcall([manual, done], lesson, today, today, at(14, 0)), { rollcall: done });
    // Другая подгруппа в то же время и та же пара неделей раньше – отдельные переклички.
    assert.deepEqual(lessonRollcall([done], { ...lesson, subject: 'Химия' }, today, today, at(14, 0)), { start: true });
    assert.deepEqual(lessonRollcall([done], lesson, new Date(2026, 9, 5), today, at(14, 0)), { start: true });
});

test('беседа находится по имени группы, преподавателю не подходит', () => {
    const chats = [{ id: -1, settings: { group: null } }, { id: -2, settings: { group: { name: '2бАС1' } } }];
    assert.equal(chatOfSubject(chats, { kind: 'group', id: 5, name: '2бАС1' })?.id, -2);
    assert.equal(chatOfSubject(chats, { kind: 'group', id: 6, name: '2бАС2' }), null);
    assert.equal(chatOfSubject(chats, { kind: 'teacher', name: '2бАС1' }), null);
});

test('сбой при старте повторяется, а не прячет раздел', async () => {
    let calls = 0;
    const load = async () => { if (++calls < 3) throw new Error('503'); return [{ id: -1 }]; };
    assert.deepEqual(await bootRollcallChats(load, [1, 1]), [{ id: -1 }]);
    assert.equal(calls, 3);
});

test('вне соцсети раздел закрыт и сервер не спрашивают', async () => {
    globalThis.fetch = () => { throw new Error('запроса быть не должно'); };
    assert.equal(rollcallAvailable(), false);
    assert.deepEqual(await loadRollcallChats(), []);
});
