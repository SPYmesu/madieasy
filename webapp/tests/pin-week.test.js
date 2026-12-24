// node --experimental-detect-module --test webapp/tests/
import { test } from 'node:test';
import assert from 'node:assert/strict';

globalThis.location = { search: '' };
const local = new Map();
globalThis.localStorage = {
    getItem: k => local.get(k) ?? null, setItem: (k, v) => { local.set(k, String(v)); }, removeItem: k => { local.delete(k); },
};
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

test('пин живёт до конца семестра и не переходит в следующий', async () => {
    const { pinCutoff } = await import('../js/notes-pins.js');
    const { epochDays } = await import('../js/dateutil.js');
    const day = (y, m, d) => new Date(y, m - 1, d);
    assert.equal(pinCutoff(day(2026, 12, 23)), epochDays(day(2026, 8, 31)));
    assert.equal(pinCutoff(day(2027, 1, 20)), epochDays(day(2026, 8, 31)));
    assert.equal(pinCutoff(day(2027, 6, 1)), epochDays(day(2027, 2, 1)));
    // Первая неделя семестра: прошлая неделя ещё нужна.
    assert.equal(pinCutoff(day(2026, 9, 1)), epochDays(day(2026, 8, 24)));
});

test('открепить снимает и прежние пины слота на недели того же типа', async () => {
    const { bootNotesPins, unpinLesson, pinsAtom, pinsFor } = await import('../js/notes-pins.js');
    await bootNotesPins();
    pinsAtom.set([pin(100, 'A'), pin(107, 'B'), pin(114, 'B')].map(p => ({ ...p, owner: 'g:1' })));
    await unpinLesson(114, 1, '10:00', 'g:1');
    assert.deepEqual(pinsFor('g:1').map(p => p.weekStartEpochDays), [107]);
});

/** Новый запуск страницы: свой экземпляр модуля, хранилище прежнее. */
let starts = 0;
const start = () => import(`../js/notes-pins.js?start=${++starts}`);
const group = (id, name) => ({ kind: 'group', id, name });
const put = (key, list) => { local.delete(`${key}.n`); local.delete(`${key}.0`); local.set(key, JSON.stringify(list)); };
const ownersOf = m => [m.notesAtom, m.eventsAtom, m.pinsAtom].map(a => a.get().map(x => x.owner));
/** По одной записи каждого вида под ключом `owner`. */
const putAll = owner => {
    put('app.lessonNotes', [{ owner, subject: 'A', dayOfWeek: 1, date: '', text: 'было' }]);
    put('app.dayEvents', [{ owner, id: 1 }]);
    put('app.lessonPins', [{ ...pin(100_000, 'A'), owner }]);
};
/** Пока идёт `run`, ключи под `pattern` в localStorage не помещаются. */
async function full(pattern, run) {
    const { setItem } = localStorage;
    localStorage.setItem = (k, v) => { if (pattern.test(k)) throw new Error('quota'); setItem(k, v); };
    try { return await run(); } finally { localStorage.setItem = setItem; }
}

test('владелец очной группы – имя: новый id записей не отрывает, прежний чужих не показывает', async () => {
    local.clear();
    const m = await start();
    assert.equal(m.noteOwner(group(1, '1бИТС1')), m.noteOwner(group(9, '1бИТС1')));
    assert.notEqual(m.noteOwner(group(1, '1бИТС1')), m.noteOwner(group(1, '2бИТС1')));
});

test('записи прежних версий переходят от id и пустого владельца к имени, чужие остаются', async () => {
    for (const [owner, expected] of [['g:1', 'g:1бИТС1'], ['', 'g:1бИТС1'], ['g:2', 'g:2'], ['t:1', 't:1']]) {
        local.clear();
        putAll(owner);
        const m = await start();
        m.rememberSubject(group(1, '1бИТС1'));
        await m.bootNotesPins();
        assert.deepEqual(ownersOf(m), [[expected], [expected], [expected]], owner);
        const next = await start();
        await next.bootNotesPins();
        assert.deepEqual(ownersOf(next), ownersOf(m), owner);
    }
});

test('прежние записи достаются тому, у кого был id, а не группе, получившей его потом', async () => {
    local.clear();
    let m = await start();
    m.rememberSubject(group(1, '1бИТС1'));
    m.rememberSubject(group(1, '2бИТС1'));
    // Победила версия из облака, где ключи ещё прежние, – в любой из следующих запусков.
    putAll('g:1');
    m = await start();
    await m.bootNotesPins();
    assert.deepEqual(ownersOf(m), Array(3).fill(['g:1бИТС1']));
});

test('имя группы из ссылки не проверено – владельца у неё нет и прежних записей она не получает', async () => {
    local.clear();
    putAll('g:1');
    const m = await start();
    assert.equal(m.noteOwner(group(1, '#1')), null);
    m.rememberSubject(group(1, '#1'));
    await m.bootNotesPins();
    assert.deepEqual(ownersOf(m), Array(3).fill(['g:1']));
    m.rememberSubject(group(1, '1бИТС1'));
    await new Promise(done => setTimeout(done));
    assert.deepEqual(ownersOf(m), Array(3).fill(['g:1бИТС1']));
});

test('правка и удаление, ждавшие загрузки, находят запись под прежним ключом', async () => {
    const note = { owner: 'g:1', subject: 'A', dayOfWeek: 1, date: '', text: 'было' };
    const run = async action => {
        local.clear();
        putAll('g:1');
        const m = await start();
        const acting = action(m);
        m.rememberSubject(group(1, '1бИТС1'));
        await acting;
        return m;
    };
    let m = await run(x => x.saveNote({ ...note, text: 'стало', date: '2026-12-23' }, note));
    assert.deepEqual(m.notesAtom.get().map(n => [n.owner, n.text]), [['g:1бИТС1', 'стало']]);
    m = await run(x => x.deleteNote(note));
    assert.deepEqual(m.notesAtom.get(), []);
    m = await run(x => x.saveEvent({ owner: 'g:1', id: 1, text: 'стало' }));
    assert.deepEqual(m.eventsAtom.get().map(e => [e.owner, e.text]), [['g:1бИТС1', 'стало']]);
    m = await run(x => x.pinLesson({ ...pin(100_000, 'B'), owner: 'g:1' }));
    assert.deepEqual(m.pinsAtom.get().map(p => [p.owner, p.pinnedSubject]), [['g:1бИТС1', 'B']]);
    m = await run(x => x.unpinLesson(100_000, 1, '10:00', 'g:1'));
    assert.deepEqual(m.pinsAtom.get(), []);
});

test('списки не поместились – ключи меняет следующий запуск', async () => {
    local.clear();
    putAll('g:1');
    const m = await start();
    m.rememberSubject(group(1, '1бИТС1'));
    await full(/^app\.(lessonNotes|dayEvents|lessonPins)/, () => m.bootNotesPins());
    const next = await start();
    await next.bootNotesPins();
    assert.deepEqual(JSON.parse(local.get('app.dayEvents.0')).map(x => x.owner), ['g:1бИТС1']);
    assert.deepEqual(ownersOf(next), Array(3).fill(['g:1бИТС1']));
});

test('прежний ключ негде запомнить – в этой сессии он всё равно действует', async () => {
    local.clear();
    putAll('g:1');
    const m = await start();
    await full(/^app\.recordOwners$/, async () => {
        m.rememberSubject(group(1, '1бИТС1'));
        await m.bootNotesPins();
    });
    assert.deepEqual(ownersOf(m), Array(3).fill(['g:1бИТС1']));
});

test('две вкладки: записи обеих сохраняются, удалённое в одной не возвращает другая', async () => {
    local.clear();
    const note = (subject) => ({ owner: 'g:1бИТС1', subject, dayOfWeek: 1, date: '', text: subject });
    const event = (id) => ({ owner: 'g:1бИТС1', id, date: '2026-12-23', time: '10:00', text: 'x' });
    const slot = (timeSlot) => ({ weekStartEpochDays: 100_000, dayOfWeekIso: 1, timeSlot, pinnedSubject: 'A', owner: 'g:1бИТС1' });
    const [a, b] = [await start(), await start()];
    await Promise.all([a.bootNotesPins(), b.bootNotesPins()]);
    await a.saveNote(note('A'));
    await b.saveNote(note('B'));
    await a.saveEvent(event(1));
    await b.saveEvent(event(2));
    await a.pinLesson(slot('10:00'));
    await b.pinLesson(slot('12:00'));

    const seen = async () => {
        const m = await start();
        await m.bootNotesPins();
        return [m.notesAtom.get().map(n => n.subject), m.eventsAtom.get().map(e => e.id), m.pinsAtom.get().map(p => p.timeSlot)];
    };
    assert.deepEqual(await seen(), [['A', 'B'], [1, 2], ['10:00', '12:00']]);

    // Вкладка b помнит и то, что a сейчас удалит.
    await a.deleteNote(note('B'));
    await a.deleteEvent(event(2));
    await a.unpinLesson(100_000, 1, '12:00', 'g:1бИТС1');
    await b.saveNote(note('C'));
    await b.saveEvent(event(3));
    await b.pinLesson(slot('14:00'));
    assert.deepEqual(await seen(), [['A', 'C'], [1, 3], ['10:00', '14:00']]);
});

test('открытая вкладка показывает записанное в другой', async () => {
    local.clear();
    const listeners = [];
    globalThis.addEventListener = (type, fn) => { if (type === 'storage') listeners.push(fn); };
    const [a, b] = [await start(), await start()];
    await a.bootNotesPins();
    delete globalThis.addEventListener;
    await b.saveNote({ owner: 'g:1бИТС1', subject: 'B', dayOfWeek: 1, date: '', text: 'b' });
    await Promise.all(listeners.map(fn => fn({ key: 'app.lessonNotes.0' })));
    assert.deepEqual(a.notesAtom.get().map(n => n.subject), ['B']);
});

test('пин прошлого семестра не возвращается ни с правкой другого слота, ни из другой вкладки', async () => {
    local.clear();
    const old = { weekStartEpochDays: 7, dayOfWeekIso: 1, timeSlot: '08:00', pinnedSubject: 'A', owner: 'g:1бИТС1' };
    put('app.lessonPins', [old, { ...old, weekStartEpochDays: 100_002, timeSlot: '10:00' }]);
    const listeners = [];
    globalThis.addEventListener = (type, fn) => { if (type === 'storage') listeners.push(fn); };
    const m = await start();
    await m.bootNotesPins();
    delete globalThis.addEventListener;
    await Promise.all(listeners.map(fn => fn({ key: 'app.lessonPins.0' })));
    await m.unpinLesson(100_002, 1, '10:00', 'g:1бИТС1');
    assert.deepEqual(m.pinsAtom.get(), []);
});

test('правка, которую некуда было записать, сохраняется со следующей', async () => {
    local.clear();
    const note = (subject) => ({ owner: 'g:1бИТС1', subject, dayOfWeek: 1, date: '', text: subject });
    const m = await start();
    await m.bootNotesPins();
    await m.saveNote(note('A'));
    await m.saveNote(note('B'));
    await full(/^app\.lessonNotes/, async () => {
        await m.saveNote(note('C'));
        await m.deleteNote(note('A'));
    });
    assert.deepEqual(m.notesAtom.get().map(n => n.subject), ['B', 'C']);
    // Другая вкладка тем временем удалила B: её правка тоже в силе.
    const other = await start();
    await other.bootNotesPins();
    await other.deleteNote(note('B'));
    await m.saveNote(note('D'));
    assert.deepEqual(m.notesAtom.get().map(n => n.subject), ['C', 'D']);
    const next = await start();
    await next.bootNotesPins();
    assert.deepEqual(next.notesAtom.get().map(n => n.subject), ['C', 'D']);
});

test('незаписанная правка не перебивает более новую из другой вкладки', async () => {
    local.clear();
    const note = (subject, text) => ({ owner: 'g:1бИТС1', subject, dayOfWeek: 1, date: '', text });
    const texts = m => m.notesAtom.get().map(n => n.text);
    const listeners = [];
    globalThis.addEventListener = (type, fn) => { if (type === 'storage') listeners.push(fn); };
    const m = await start();
    await m.bootNotesPins();
    delete globalThis.addEventListener;
    await m.saveNote(note('X', 'v0'));
    await full(/^app\.lessonNotes/, () => m.saveNote(note('X', 'v1')));
    assert.deepEqual(texts(m), ['v1']);
    const other = await start();
    await other.bootNotesPins();
    await other.saveNote(note('X', 'v2'));
    await Promise.all(listeners.map(fn => fn({ key: 'app.lessonNotes.0' })));
    assert.deepEqual(texts(m), ['v2']);
    // Вернули прежнее значение – отвергнутая правка не оживает.
    await other.saveNote(note('X', 'v0'));
    await m.saveNote(note('Y', 'y'));
    assert.deepEqual(texts(m), ['v0', 'y']);
});

test('две записи на одном месте: незаписанное удаление всё равно применяется', async () => {
    local.clear();
    const at = (text) => ({ owner: 'g:1бИТС1', subject: 'X', dayOfWeek: 1, date: '', text });
    put('app.lessonNotes', [at('из пустого владельца'), at('из id')]);
    const m = await start();
    await m.bootNotesPins();
    await full(/^app\.lessonNotes/, () => m.deleteNote(at('')));
    await m.saveNote({ ...at('y'), subject: 'Y' });
    assert.deepEqual(m.notesAtom.get().map(n => n.text), ['y']);
});
