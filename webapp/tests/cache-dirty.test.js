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

test('облако поменяли с другого устройства – побеждает облако, а не офлайн-правка', async () => {
    cloudData.set('notes', 'base');
    local.set('notes', 'base');
    cloudFails = true;
    const s1 = await session(5);
    await s1.store.set('notes', 'offline');

    cloudFails = false;
    cloudData.set('notes', 'other-device');
    const s2 = await session(6);
    assert.equal(await s2.store.get('notes'), 'other-device');
    assert.equal(cloudData.get('notes'), 'other-device');
    assert.equal(local.get('notes'), 'other-device');
});

test('нарезанный документ досылается целиком, порванный в облаке заменяется', async () => {
    const big = { text: 'я'.repeat(8000) };
    cloudFails = true;
    const s1 = await session(7);
    await s1.store.setJson('doc', big);

    // Прошлая оборванная запись: число кусков есть, кусков нет.
    cloudFails = false;
    cloudData.set('doc.n', '3');
    const s2 = await session(8);
    await s2.store.flushDirty();
    assert.match(cloudData.get('doc.n'), /^3\//);
    assert.deepEqual(JSON.parse([0, 1, 2].map(i => cloudData.get(`doc.${i}`)).join('')), big);
    assert.deepEqual(await s2.store.getJson('doc'), big);
});

test('куски от разных записей – порванный документ, а не правка с другого устройства', async () => {
    const a = { text: 'а'.repeat(5000) };
    const b = { text: 'б'.repeat(5000) };
    cloudFails = false;
    const s1 = await session(9);
    await s1.store.setJson('mix', a);
    // Оборванная перезапись: дошёл только первый кусок новой версии.
    cloudFails = true;
    const s2 = await session(10);
    await s2.store.setJson('mix', b);
    cloudFails = false;
    cloudData.set('mix.0', JSON.stringify(b).slice(0, 3500));

    const s3 = await session(11);
    assert.deepEqual(await s3.store.getJson('mix'), b);
    assert.deepEqual(JSON.parse([0, 1].map(i => cloudData.get(`mix.${i}`)).join('')), b);
});
