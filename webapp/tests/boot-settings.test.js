// node --experimental-detect-module --test webapp/tests/
import { test } from 'node:test';
import assert from 'node:assert/strict';

const cloudData = new Map();
let local = new Map();
let cloudFails = false;
let delay = () => 0;   // задержка ответа облака по ключу, мс
globalThis.location = { search: '' };
globalThis.localStorage = {
    getItem: k => local.get(k) ?? null,
    setItem: (k, v) => { local.set(k, String(v)); },
    removeItem: k => { local.delete(k); },
};
const answer = (key, cb, fn) => setTimeout(() => (cloudFails ? cb('fail') : cb(null, fn())), delay(key));
globalThis.window = {
    Telegram: {
        WebApp: {
            initData: 'query_id=Z9_TEST_NONEXISTENT',
            initDataUnsafe: { user: { id: 1 } },
            CloudStorage: {
                getKeys: cb => answer('', cb, () => [...cloudData.keys()]),
                getItems: (ks, cb) => answer('', cb, () => Object.fromEntries(ks.map(k => [k, cloudData.get(k) ?? '']))),
                getItem: (k, cb) => answer(k, cb, () => cloudData.get(k) ?? ''),
                setItem: (k, v, cb) => answer(k, cb, () => { cloudData.set(k, v); return true; }),
                removeItem: (k, cb) => answer(k, cb, () => { cloudData.delete(k); return true; }),
            },
        },
    },
};
const { atom } = await import('../js/state.js');
const { store } = await import('../js/cache.js');
const { bootSettings } = await import('../js/boot-settings.js');

const newState = () => ({
    settings: atom({ language: 'ru' }), customColors: atom(null), selectedSubject: atom(null), selectedGroup: atom(null),
});
const reset = () => { cloudData.clear(); local = new Map(); cloudFails = false; delay = () => 0; };
const group = { kind: 'group', id: 1, name: '1бИТС1' };

test('прежняя модель переносится в выбранный субъект', async () => {
    reset();
    await store.setJson('app.selectedGroup', { id: 1, name: '1бИТС1' });
    const state = newState();
    await bootSettings(state);
    assert.deepEqual(state.selectedSubject.get(), group);
    assert.deepEqual(state.selectedGroup.get(), { id: 1, name: '1бИТС1' });
});

/** Выбор и его давние ключи в облаке, сам выбор удалён без связи. */
async function removedOffline(name) {
    reset();
    await store.setJson('app.selectedSubject', group);
    await store.setJson('app.selectedGroup', { id: 1, name: '1бИТС1' });
    await store.setJson('app.educationForm', 'extramural');
    await store.setJson('app.zaochSelection', { group: 'Z9_TEST_NONEXISTENT' });
    cloudFails = true;
    const offline = (await import(`../js/cache.js?${name}`)).store;
    await offline.remove('app.selectedSubject');
    await offline.remove('app.selectedGroup');
    cloudFails = false;
}

test('выбор удалён офлайн, досылка быстрая: старт не ждёт прежнюю группу и не возвращает давний выбор', async () => {
    await removedOffline('fast');
    delay = k => (k.startsWith('app.selectedGroup') ? 1400 : 0);
    const state = newState();
    const from = Date.now();
    await bootSettings(state);
    assert.equal(state.selectedSubject.get(), null);
    assert.ok(Date.now() - from < 1000, `старт занял ${Date.now() - from} мс`);
});

/** Прежний выбор и давние ключи на месте, удаление прервано сразу после пометки. */
async function interruptedRemoval() {
    reset();
    await store.setJson('app.selectedSubject', group);
    await store.setJson('app.educationForm', 'extramural');
    await store.setJson('app.zaochSelection', { group: 'Z9_TEST_NONEXISTENT' });
    const state = newState();
    await bootSettings(state);
    await settle();
    const before = [new Map(local), new Map(cloudData)];
    state.selectedSubject.set(null);
    const mark = local.get('app.subjectRemoved');
    await settle();
    [local] = before;
    cloudData.clear();
    for (const [k, v] of before[1]) cloudData.set(k, v);
    local.set('app.subjectRemoved', mark);
}
// С запасом: под нагрузкой цепочка записей иногда не укладывалась в 100 мс.
const settle = () => new Promise(done => setTimeout(done, 500));

test('удаление прервали сразу после пометки: прежний выбор не возвращается, пока его не сделают снова', async () => {
    await interruptedRemoval();
    for (let start = 0; start < 2; start++) {
        const state = newState();
        await bootSettings(state);
        await settle();
        assert.equal(state.selectedSubject.get(), null);
    }
    const state = newState();
    await bootSettings(state);
    state.selectedSubject.set({ ...group });
    await settle();
    const next = newState();
    await bootSettings(next);
    assert.deepEqual(next.selectedSubject.get(), group);
});

test('после прерванного удаления выбор с другого устройства остаётся', async () => {
    await interruptedRemoval();
    const other = { kind: 'group', id: 2, name: '2бИТС1' };
    // У другого устройства своё зеркало: здесь остаётся прежний выбор.
    const mine = local;
    local = new Map(mine);
    await (await import('../js/cache.js?other')).store.setJson('app.selectedSubject', other);
    local = mine;
    const state = newState();
    await bootSettings(state);
    await settle();
    assert.deepEqual(state.selectedSubject.get(), other);
    // Напрямую: store при пустом облаке ответил бы из зеркала.
    assert.deepEqual(JSON.parse(cloudData.get('app.selectedSubject.0')), other);
});

/** Выбор `subject` после прерванного удаления; страницу закрыли, пока он писался. `landed` – до облака дошёл. */
async function interruptedPick(subject, landed) {
    await interruptedRemoval();
    const state = newState();
    await bootSettings(state);
    await settle();
    const before = [new Map(local), new Map(cloudData)];
    state.selectedSubject.set(subject);
    const mark = local.get('app.subjectRemoved');
    await settle();
    if (!landed) {
        [local] = before;
        cloudData.clear();
        for (const [k, v] of before[1]) cloudData.set(k, v);
    }
    local.set('app.subjectRemoved', mark);
    const next = newState();
    await bootSettings(next);
    await settle();
    // И на экране, и в облаке.
    assert.deepEqual(JSON.parse(cloudData.get('app.selectedSubject.0')), next.selectedSubject.get());
    assert.equal(local.get('app.subjectRemoved'), 'true');
    return next.selectedSubject.get();
}

test('выбор после прерванного удаления виден, даже если страницу закрыли, пока он писался', async () => {
    const other = { kind: 'group', id: 3, name: '3бИТС1' };
    for (const landed of [true, false]) {
        assert.deepEqual(await interruptedPick({ ...group }, landed), group, `та же группа, дошёл: ${landed}`);
        assert.deepEqual(await interruptedPick(other, landed), other, `другая группа, дошёл: ${landed}`);
    }
});

test('удаление дошло, а выбранное следом – нет: выбор восстанавливается, в том числе с опоздавшим облаком', async () => {
    const picked = { kind: 'group', id: 3, name: '3бИТС1' };
    for (const late of [false, true]) {
        await interruptedRemoval();
        await store.setJson('app.settings', { language: 'ru' });
        await store.setJson('app.customColors', { a: 1 });
        const mark = JSON.parse(local.get('app.subjectRemoved'));
        if (late) {
            // Удалено без связи: на устройстве пусто и ждёт досылки.
            cloudFails = true;
            await (await import('../js/cache.js?gone')).store.remove('app.selectedSubject');
            cloudFails = false;
        } else {
            await store.remove('app.selectedSubject');
        }
        local.set('app.subjectRemoved', JSON.stringify({ ...mark, picked }));
        const state = newState();
        await (late ? lateBoot(state) : bootSettings(state));
        await settle();
        assert.deepEqual(state.selectedSubject.get(), picked, `опоздало: ${late}`);
        assert.deepEqual(JSON.parse(cloudData.get('app.selectedSubject.0')), picked, `опоздало: ${late}`);
        assert.equal(local.get('app.subjectRemoved'), 'true');
    }
});

test('удаление дошло, пометка осталась: старт её закрывает и такой же выбор с другого устройства виден', async () => {
    await interruptedRemoval();
    await store.remove('app.selectedSubject');
    await bootSettings(newState());
    assert.equal(local.get('app.subjectRemoved'), 'true');
    cloudData.set('app.selectedSubject.n', '1//');
    cloudData.set('app.selectedSubject.0', JSON.stringify(group));
    const state = newState();
    await bootSettings(state);
    assert.deepEqual(state.selectedSubject.get(), group);
});

test('законченное удаление не закрывает пометку о ещё не записанном выборе', async () => {
    reset();
    await store.setJson('app.selectedSubject', group);
    const state = newState();
    await bootSettings(state);
    await settle();
    const picked = { kind: 'group', id: 3, name: '3бИТС1' };
    // Удаление пишется быстро, выбор – долго.
    const cs = globalThis.window.Telegram.WebApp.CloudStorage;
    const { setItem } = cs;
    cs.setItem = (k, v, cb) => setTimeout(() => setItem(k, v, cb), k.startsWith('app.selectedSubject') ? 1000 : 0);
    try {
        state.selectedSubject.set(null);
        state.selectedSubject.set(picked);
        await settle();
        assert.equal(cloudData.has('app.selectedSubject.n'), false);
        assert.deepEqual(JSON.parse(local.get('app.subjectRemoved')).picked, picked);
        await new Promise(done => setTimeout(done, 3000));
    } finally { cs.setItem = setItem; }
    assert.equal(local.get('app.subjectRemoved'), 'true');
});

test('удаление из другой вкладки: старт не закрывает чужую пометку', async () => {
    await interruptedRemoval();
    const other = { kind: 'group', id: 2, name: '2бИТС1' };
    cloudData.set('app.selectedSubject.0', JSON.stringify(other));
    const theirs = JSON.stringify({ subjects: [other], id: 'theirs' });
    delay = () => 50;
    const boot = bootSettings(newState());
    local.set('app.subjectRemoved', theirs);
    await boot;
    delay = () => 0;
    await settle();
    assert.equal(local.get('app.subjectRemoved'), theirs);
});

test('два удаления подряд прервали: не возвращается ни один из прежних выборов', async () => {
    await interruptedRemoval();
    const stored = new Map(cloudData);
    const mirror = new Map(local);
    const state = newState();
    await bootSettings(state);
    state.selectedSubject.set({ kind: 'group', id: 3, name: '3бИТС1' });
    state.selectedSubject.set(null);
    const mark = local.get('app.subjectRemoved');
    await settle();
    // До хранилища не дошло ничего, там самый первый выбор.
    local = mirror;
    local.set('app.subjectRemoved', mark);
    cloudData.clear();
    for (const [k, v] of stored) cloudData.set(k, v);
    const next = newState();
    await bootSettings(next);
    assert.equal(next.selectedSubject.get(), null);
});

test('тот же выбор, сделанный заново после удаления, не удаляется', async () => {
    reset();
    await store.setJson('app.selectedSubject', group);
    const state = newState();
    await bootSettings(state);
    await settle();
    state.selectedSubject.set(null);
    state.selectedSubject.set({ ...group });
    await settle();
    const next = newState();
    await bootSettings(next);
    assert.deepEqual(next.selectedSubject.get(), group);
});

/** Старт, который не дождался облака и взял копию с устройства; возвращается, когда ответ пришёл. */
async function lateBoot(state) {
    delay = () => 300;
    const timers = globalThis.setTimeout;
    globalThis.setTimeout = (fn, ms, ...a) => timers(fn, ms === 4000 ? 50 : ms, ...a);
    try { await bootSettings(state); } finally { globalThis.setTimeout = timers; }
    await new Promise(done => setTimeout(done, 4000));
    delay = () => 0;
}

test('опоздавший ответ облака применяется, но обратно не пишется', async () => {
    reset();
    await store.setJson('app.settings', { language: 'ru' });
    // Копия на устройстве старее облака.
    cloudData.set('app.settings.0', JSON.stringify({ language: 'en' }));
    const cs = globalThis.window.Telegram.WebApp.CloudStorage;
    const { setItem } = cs;
    const written = [];
    cs.setItem = (k, v, cb) => { written.push(k); setItem(k, v, cb); };
    const state = newState();
    try { await lateBoot(state); } finally { cs.setItem = setItem; }
    assert.deepEqual(state.settings.get(), { language: 'en' });
    assert.deepEqual(written.filter(k => k.startsWith('app.settings')), []);
});

test('облако опоздало после прерванного удаления: свой выбор записан, чужой новый – показан', async () => {
    const picked = { kind: 'group', id: 3, name: '3бИТС1' };
    const other = { kind: 'group', id: 2, name: '2бИТС1' };
    for (const [inCloud, expected] of [[group, picked], [other, other]]) {
        await interruptedRemoval();
        // Копии настроек и цветов на устройстве: иначе старт ждал бы облако ради них.
        await store.setJson('app.settings', { language: 'ru' });
        await store.setJson('app.customColors', { a: 1 });
        local.set('app.subjectRemoved', JSON.stringify({ ...JSON.parse(local.get('app.subjectRemoved')), picked }));
        cloudData.set('app.selectedSubject.0', JSON.stringify(inCloud));
        const state = newState();
        await lateBoot(state);
        assert.deepEqual(state.selectedSubject.get(), expected);
        assert.deepEqual(state.selectedGroup.get(), { id: expected.id, name: expected.name });
        assert.deepEqual(JSON.parse(cloudData.get('app.selectedSubject.0')), expected);
        assert.equal(local.get('app.subjectRemoved'), 'true');
    }
});

test('выбор сделали и сбросили до ответа облака: ответ его не возвращает', async () => {
    await removedOffline('touched');
    await store.setJson('app.settings', { language: 'ru' });
    await store.setJson('app.customColors', { a: 1 });
    cloudData.set('app.selectedSubject.0', JSON.stringify({ kind: 'group', id: 2, name: '2бИТС1' }));
    const state = newState();
    const boot = lateBoot(state);
    await new Promise(done => setTimeout(done, 200));
    assert.equal(state.selectedSubject.get(), null);
    state.selectedSubject.set({ ...group });
    state.selectedSubject.set(null);
    await boot;
    assert.equal(state.selectedSubject.get(), null);
});

test('выбор удалён офлайн, облако медленное: старт укладывается в свой срок', async () => {
    await removedOffline('slow');
    delay = () => 1400;
    const state = newState();
    const from = Date.now();
    await bootSettings(state);
    assert.equal(state.selectedSubject.get(), null);
    assert.ok(Date.now() - from < 6000, `старт занял ${Date.now() - from} мс`);
});

test('другая группа получила id прежней – кэш расписания прежней не остаётся', async () => {
    for (const [from, to, kept] of [['1бИТС1', '2бИТС1', false], ['#1', '1бИТС1', true]]) {
        reset();
        await store.setJson('app.selectedSubject', { ...group, name: from });
        await store.setJson('app.cachedSchedule', { groupId: 1 });
        const state = newState();
        await bootSettings(state);
        state.selectedSubject.set({ ...group, name: to });
        assert.equal(!!await store.getJson('app.cachedSchedule'), kept, to);
    }
});
