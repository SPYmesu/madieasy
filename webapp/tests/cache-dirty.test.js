// node --experimental-detect-module --test webapp/tests/
import { test } from 'node:test';
import assert from 'node:assert/strict';

const cloudData = new Map();
let cloudFails = false;
const local = new Map();
globalThis.location = { search: '' };
globalThis.localStorage = {
    getItem: (k) => local.get(k) ?? null,
    setItem: (k, v) => { local.set(k, String(v)); },
    removeItem: (k) => { local.delete(k); },
};
globalThis.window = {
    Telegram: {
        WebApp: {
            initData: 'query_id=Z9_TEST_NONEXISTENT',
            CloudStorage: {
                getItem: (k, cb) => cb(cloudFails ? 'fail' : null, cloudData.get(k) ?? ''),
                setItem: (k, v, cb) => { if (cloudFails) return cb('fail'); cloudData.set(k, v); cb(null, true); },
                removeItem: (k, cb) => { if (cloudFails) return cb('fail'); cloudData.delete(k); cb(null, true); },
            },
        },
    },
};
// Каждая «сессия» – свой экземпляр модуля: флаг «облако мертво» живёт в нём.
const session = (n) => import(`../js/cache.js?session=${n}`);

test('запись при мёртвом облаке переживает следующую сессию и уходит в облако', async () => {
    cloudData.set('sel', 'old');
    local.set('sel', 'old');
    cloudFails = true;
    const s1 = await session(1);
    await s1.store.set('sel', 'new');
    assert.equal(local.get('sel'), 'new');

    cloudFails = false;
    const s2 = await session(2);
    assert.equal(await s2.store.get('sel'), 'new');
    assert.equal(cloudData.get('sel'), 'new');
    // Флаг снят: дальше облако снова источник правды.
    cloudData.set('sel', 'from-other-device');
    assert.equal(await s2.store.get('sel'), 'from-other-device');
});

test('удаление при мёртвом облаке не воскресает из облака', async () => {
    cloudData.set('note', 'x');
    local.set('note', 'x');
    cloudFails = true;
    const s1 = await session(3);
    await s1.store.remove('note');

    cloudFails = false;
    const s2 = await session(4);
    assert.equal(await s2.store.get('note'), null);
    assert.equal(cloudData.has('note'), false);
});
