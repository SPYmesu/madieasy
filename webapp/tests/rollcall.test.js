// node --experimental-detect-module --test webapp/tests/
import { test } from 'node:test';
import assert from 'node:assert/strict';

globalThis.location = { search: '' };
globalThis.localStorage = { getItem: () => null, setItem() {}, removeItem() {} };
globalThis.window = {};
const {
    lessonRollcall, chatOfSubject, rollcallAvailable, loadRollcallChats, bootRollcallChats,
    rollcallApi, rollcallHistory, loadRollcallHistory, startRollcall, settingsSaver, rollcallHistoryStale,
} = await import('../js/rollcall.js');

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

const deferred = () => {
    let resolve, reject;
    const promise = new Promise((ok, fail) => { resolve = ok; reject = fail; });
    return { promise, resolve, reject };
};
const failure = (status) => Object.assign(new Error(String(status)), { status });

test('опоздавший ответ не затирает более новую историю', async () => {
    const old = deferred(), fresh = deferred();
    const answers = [old, fresh];
    rollcallApi.history = () => answers.shift().promise;
    const first = loadRollcallHistory(-10), second = loadRollcallHistory(-10);
    fresh.resolve([{ id: 1 }]);
    await second;
    old.resolve([]);
    assert.deepEqual(await first, [{ id: 1 }]);
    assert.deepEqual(rollcallHistory.get()[-10], [{ id: 1 }]);
});

test('запущенная перекличка видна и без ответа истории', async () => {
    const old = deferred();
    rollcallApi.history = () => old.promise;
    const first = loadRollcallHistory(-11);
    rollcallApi.start = async () => ({ id: 2, finishedAt: null });
    rollcallApi.history = async () => { throw failure(502); };
    await startRollcall(-11, {});
    old.resolve([]);
    await first;
    assert.deepEqual(rollcallHistory.get()[-11], [{ id: 2, finishedAt: null }]);
});

test('не загрузившаяся история повторяется, отказ в доступе – нет', async () => {
    for (const [chat, status, again] of [[-12, 502, true], [-13, undefined, true], [-14, 403, false], [-15, 404, false]]) {
        rollcallApi.history = async () => { throw failure(status); };
        await assert.rejects(loadRollcallHistory(chat));
        assert.equal(rollcallHistoryStale(chat), again);
    }
    rollcallApi.history = async () => [{ id: 3, finishedAt: '2026-10-12T10:00:00Z' }];
    await loadRollcallHistory(-12);
    assert.equal(rollcallHistoryStale(-12), false);
});

test('опоздавший отказ в доступе не останавливает обновление', async () => {
    const old = deferred(), fresh = deferred();
    const answers = [old, fresh];
    rollcallApi.history = () => answers.shift().promise;
    const first = loadRollcallHistory(-17), second = loadRollcallHistory(-17);
    fresh.resolve([{ id: 4, finishedAt: null }]);
    await second;
    old.reject(failure(403));
    await assert.rejects(first);
    assert.equal(rollcallHistoryStale(-17), true);
});

test('ошибка одного сохранения не отменяет другое, запросы идут по очереди', async () => {
    for (const failed of ['birthdays', 'morning']) {
        const sent = [], drawn = [];
        let server = { birthdays: false, morning: false };
        rollcallApi.saveSettings = async (id, patch) => {
            sent.push(patch);
            if (failed in patch) throw failure(502);
            server = { ...server, ...patch };
            return { id, settings: server };
        };
        const save = settingsSaver({ id: -16, settings: server }, c => drawn.push(c.settings));
        const first = save({ birthdays: true }), second = save({ morning: true });
        assert.equal(sent.length, 0);
        const results = await Promise.allSettled([first, second]);
        assert.deepEqual(results.map(r => r.status === 'rejected'), [failed === 'birthdays', failed === 'morning']);
        assert.deepEqual(drawn, [{ birthdays: failed !== 'birthdays', morning: failed !== 'morning' }]);
    }
});
