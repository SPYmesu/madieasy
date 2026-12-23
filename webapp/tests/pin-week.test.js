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

test('перенос, прерванный закрытием страницы, заканчивает следующий запуск', async () => {
    local.clear();
    local.set('app.dayEvents', JSON.stringify([{ owner: 'g:1', id: 1 }]));
    // Заметки уже переехали, события и пины – нет.
    local.set('app.lessonNotes', JSON.stringify([{ owner: 'g:9', subject: 'A' }]));
    local.set('app.ownerMoves', JSON.stringify([{ from: 'g:1', to: 'g:9', at: Date.now() }]));
    const m = await import('../js/notes-pins.js?resumed');
    await m.bootNotesPins();
    assert.deepEqual([...m.notesAtom.get(), ...m.eventsAtom.get()].map(x => x.owner), ['g:9', 'g:9']);
});

test('перенос, который не записался, повторяет следующий запуск', async () => {
    for (const early of [true, false]) {
        local.clear();
        local.set('app.dayEvents', JSON.stringify([{ owner: 'g:1', id: 1 }]));
        const { setItem } = localStorage;
        // Не помещаются только сами списки.
        localStorage.setItem = (k, v) => { if (k.startsWith('app.dayEvents')) throw new Error('quota'); setItem(k, v); };
        const m = await import(`../js/notes-pins.js?full${early}`);
        if (!early) await m.bootNotesPins();
        await m.moveOwner('g:1', 'g:9');
        localStorage.setItem = setItem;

        await (await import(`../js/notes-pins.js?full2${early}`)).bootNotesPins();
        assert.deepEqual(JSON.parse(local.get('app.dayEvents.0')).map(x => x.owner), ['g:9']);
    }
    local.clear();
});

test('победила версия из облака с прежним id – перенос применяется снова, но не дольше месяца', async () => {
    local.clear();
    await (await import('../js/notes-pins.js?won1')).moveOwner('g:1', 'g:9');
    local.set('app.dayEvents', JSON.stringify([{ owner: 'g:1', id: 1 }]));
    const won = await import('../js/notes-pins.js?won2');
    await won.bootNotesPins();
    assert.deepEqual(won.eventsAtom.get().map(x => x.owner), ['g:9']);

    const now = Date.now;
    Date.now = () => now() + 31 * 86_400_000;
    try {
        // МАДИ мог отдать прежний id другой группе.
        local.delete('app.dayEvents.n');
        local.set('app.dayEvents', JSON.stringify([{ owner: 'g:1', id: 2 }]));
        const old = await import('../js/notes-pins.js?won3');
        await old.bootNotesPins();
        assert.deepEqual(old.eventsAtom.get().map(x => x.owner), ['g:1']);
    } finally { Date.now = now; }
    local.clear();
});

test('пометка о переносе не записалась – сам перенос всё равно выполняется', async () => {
    local.clear();
    const m = await import('../js/notes-pins.js?nomark');
    await m.bootNotesPins();
    m.eventsAtom.set([{ owner: 'g:1', id: 1 }]);
    const { setItem } = localStorage;
    localStorage.setItem = (k, v) => { if (k === 'app.ownerMoves') throw new Error('quota'); setItem(k, v); };
    try { await m.moveOwner('g:1', 'g:9'); } finally { localStorage.setItem = setItem; }
    assert.deepEqual(m.eventsAtom.get().map(x => x.owner), ['g:9']);
    assert.deepEqual(JSON.parse(local.get('app.dayEvents.0')).map(x => x.owner), ['g:9']);
    local.clear();
});

test('прежний id выдали другой группе и её выбрали – перенос с него больше не действует', async () => {
    local.clear();
    const m = await import('../js/notes-pins.js?reused1');
    await m.moveOwner('g:1', 'g:9');
    m.followGroup({ kind: 'group', id: 9, name: '1бИТС1' }, { id: 1, name: '2бИТС1' });
    await m.saveEvent({ owner: 'g:1', id: 7 });
    const next = await import('../js/notes-pins.js?reused2');
    await next.bootNotesPins();
    assert.deepEqual(next.eventsAtom.get().map(x => x.owner), ['g:1']);
    local.clear();
});

test('пока грузились записи, выбрали прежний id: своя группа забирает их обратно, чужая – нет', async () => {
    for (const full of [false, true]) {
        for (const [name, expected] of [['1бИТС1', 'g:1'], ['2бИТС1', 'g:9']]) {
            local.clear();
            local.set('app.dayEvents', JSON.stringify([{ owner: 'g:1', id: 1 }]));
            const m = await import(`../js/notes-pins.js?back${full}${expected}`);
            const { setItem } = localStorage;
            if (full) localStorage.setItem = (k, v) => { if (k === 'app.ownerMoves') throw new Error('quota'); setItem(k, v); };
            try {
                const moving = m.moveOwner('g:1', 'g:9');
                m.followGroup({ kind: 'group', id: 9, name: '1бИТС1' }, { id: 1, name });
                await moving;
                await new Promise(done => setTimeout(done));
            } finally { localStorage.setItem = setItem; }
            assert.deepEqual(m.eventsAtom.get().map(x => x.owner), [expected], `${name}, места нет: ${full}`);
        }
    }
    local.clear();
});

test('прежний id выдали другой группе: её записи и просмотр по ссылке не задевают перенесённые', async () => {
    local.clear();
    const m = await import('../js/notes-pins.js?viewed1');
    await m.moveOwner('g:1', 'g:9');
    const note = { owner: 'g:9', subject: 'A', dayOfWeek: 1, date: '', text: 'своя' };
    await m.saveNote(note);
    await m.saveNote({ ...note, owner: 'g:1', text: 'чужая' });
    const next = await import('../js/notes-pins.js?viewed2');
    await next.bootNotesPins();
    assert.deepEqual(next.notesAtom.get().map(n => [n.owner, n.text]), [['g:9', 'своя'], ['g:1', 'чужая']]);
    local.clear();
});

/** По одной записи каждого вида под `g:1`. */
const saves = {
    notes: m => m.saveNote({ owner: 'g:1', subject: 'A', dayOfWeek: 1, date: '' }),
    events: m => m.saveEvent({ owner: 'g:1', id: 7 }),
    pins: m => m.pinLesson({ weekStartEpochDays: 100_000, dayOfWeekIso: 1, timeSlot: 's', pinnedSubject: 'A', owner: 'g:1' }),
};

test('список групп не ответил, а запись к группе с прежним id сделали – следующий запуск её не уносит', async () => {
    for (const [kind, save] of Object.entries(saves)) {
        local.clear();
        const m = await import(`../js/notes-pins.js?unanswered1${kind}`);
        await m.moveOwner('g:1', 'g:9');
        await save(m);
        const next = await import(`../js/notes-pins.js?unanswered2${kind}`);
        await next.bootNotesPins();
        assert.deepEqual(next[`${kind}Atom`].get().map(x => x.owner), ['g:1'], kind);
    }
    local.clear();
});

test('запись, начатая до смены id и ждавшая загрузки, переезжает вместе с группой', async () => {
    for (const [kind, save] of Object.entries(saves)) {
        local.clear();
        const m = await import(`../js/notes-pins.js?waiting${kind}`);
        await Promise.all([save(m), m.moveOwner('g:1', 'g:9')]);
        assert.deepEqual(m[`${kind}Atom`].get().map(x => x.owner), ['g:9'], kind);
    }
    local.clear();
});

test('перенос начался, пока правка и удаление ждали загрузки, – прежняя запись заменяется и удаляется', async () => {
    const note = { owner: 'g:1', subject: 'A', dayOfWeek: 1, date: '', text: 'было' };
    const pinned = { ...pin(100_000, 'A'), owner: 'g:1' };
    const run = async (name, action) => {
        local.clear();
        local.set('app.lessonNotes', JSON.stringify([note]));
        local.set('app.lessonPins', JSON.stringify([pinned]));
        const m = await import(`../js/notes-pins.js?race${name}`);
        await Promise.all([action(m), m.moveOwner('g:1', 'g:9')]);
        return m;
    };
    let m = await run('save', x => x.saveNote({ ...note, text: 'стало', date: '2026-12-23' }, note));
    assert.deepEqual(m.notesAtom.get().map(n => [n.owner, n.text]), [['g:9', 'стало']]);
    m = await run('delete', x => x.deleteNote(note));
    assert.deepEqual(m.notesAtom.get(), []);
    m = await run('pin', x => x.pinLesson({ ...pinned, pinnedSubject: 'B' }));
    assert.deepEqual(m.pinsAtom.get().map(p => [p.owner, p.pinnedSubject]), [['g:9', 'B']]);
    m = await run('unpin', x => x.unpinLesson(100_000, 1, pinned.timeSlot, 'g:1'));
    assert.deepEqual(m.pinsAtom.get(), []);
    local.clear();
});

test('перенос не записался, а под прежним id уже пишут, – старое переезжает, новое остаётся', async () => {
    local.clear();
    local.set('app.lessonNotes', JSON.stringify([{ owner: 'g:1', subject: 'A' }]));
    const m = await import('../js/notes-pins.js?both1');
    const { setItem } = localStorage;
    localStorage.setItem = (k, v) => { if (k.startsWith('app.lessonNotes')) throw new Error('quota'); setItem(k, v); };
    try { await m.moveOwner('g:1', 'g:9'); } finally { localStorage.setItem = setItem; }
    await saves.pins(m);
    const next = await import('../js/notes-pins.js?both2');
    await next.bootNotesPins();
    assert.deepEqual(next.notesAtom.get().map(n => n.owner), ['g:9']);
    assert.deepEqual(next.pinsAtom.get().map(p => p.owner), ['g:1']);
    local.clear();
});

test('followGroup сообщает, что перенос негде запомнить', async () => {
    local.clear();
    const m = await import('../js/notes-pins.js?told');
    const own = { kind: 'group', id: 1, name: '1бИТС1' };
    const { setItem } = localStorage;
    localStorage.setItem = (k, v) => { if (k === 'app.ownerMoves') throw new Error('quota'); setItem(k, v); };
    try { assert.equal(m.followGroup(own, { id: 9, name: own.name }), false); } finally { localStorage.setItem = setItem; }
    assert.equal(m.followGroup(own, { id: 9, name: own.name }), true);
    await m.bootNotesPins();
    local.clear();
});

test('правка события из открытого диалога не возвращает его прежнему id группы', async () => {
    const m = await import('../js/notes-pins.js');
    await m.bootNotesPins();
    const event = { owner: 'g:1', id: 5, text: 'было' };
    m.eventsAtom.set([event]);
    await m.moveOwner('g:1', 'g:9');
    await m.saveEvent({ ...event, text: 'стало' });
    assert.deepEqual(m.eventsAtom.get().map(e => [e.owner, e.id, e.text]), [['g:9', 5, 'стало']]);
});

test('записи идут за группой только при том же имени и новом id', async () => {
    const m = await import('../js/notes-pins.js');
    await m.bootNotesPins();
    const owners = async (before, group) => {
        m.notesAtom.set([{ owner: 'g:1', subject: 'A' }]);
        m.followGroup(before, group);
        await new Promise(done => setTimeout(done));
        return m.notesAtom.get().map(n => n.owner);
    };
    const own = { kind: 'group', id: 1, name: '1бИТС1' };
    assert.deepEqual(await owners(own, { id: 9, name: '1бИТС1' }), ['g:9']);
    assert.deepEqual(await owners(own, { id: 9, name: '2бИТС1' }), ['g:1']);
    assert.deepEqual(await owners(null, { id: 9, name: '1бИТС1' }), ['g:1']);
});
