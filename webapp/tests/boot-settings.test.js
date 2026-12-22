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

test('страницу закрыли посреди удаления: давние ключи выбор не возвращают', async () => {
    reset();
    await store.setJson('app.selectedSubject', group);
    const state = newState();
    await bootSettings(state);
    // Дальше – как если бы ни одно удаление не успело, осталась только пометка.
    state.selectedSubject.set(null);
    assert.equal(local.get('app.subjectRemoved'), 'true');
    await new Promise(done => setTimeout(done, 50));
    local = new Map([['app.subjectRemoved', 'true']]);
    cloudData.clear();
    await store.setJson('app.educationForm', 'extramural');
    await store.setJson('app.zaochSelection', { group: 'Z9_TEST_NONEXISTENT' });
    const next = newState();
    await bootSettings(next);
    assert.equal(next.selectedSubject.get(), null);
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
