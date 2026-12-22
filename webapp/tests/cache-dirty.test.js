// node --experimental-detect-module --test webapp/tests/
import { test } from 'node:test';
import assert from 'node:assert/strict';

const cloudData = new Map();
let cloudFails = false;
let local = new Map();
// Сколько записей облако ещё примет до обрыва связи.
let writesLeft = Infinity;
const refuse = () => cloudFails || writesLeft-- <= 0;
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
                setItem: (k, v, cb) => { if (refuse()) return cb('fail'); cloudData.set(k, v); cb(null, true); },
                removeItem: (k, cb) => { if (refuse()) return cb('fail'); cloudData.delete(k); cb(null, true); },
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
    assert.deepEqual(await s2.store.getJson('doc'), big);
    local = new Map();
    assert.deepEqual(await (await session('8-other')).store.getJson('doc'), big);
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
    local = new Map();
    assert.deepEqual(await (await session('11-other')).store.getJson('mix'), b);
});

test('обрыв записи в любой точке: другое устройство видит целую версию, своя правка доходит', async () => {
    const before = { text: 'а'.repeat(9000) };
    const after = { text: 'б'.repeat(8000) };
    const later = { text: 'в'.repeat(8000) };
    for (let n = 0; n < 9; n++) {
        const key = `cut${n}`;
        const phone = new Map();
        const desktop = new Map();
        cloudFails = false;
        writesLeft = Infinity;
        local = desktop;
        await (await session(`cut-a${n}`)).store.setJson(key, before);

        writesLeft = n;
        const broken = await session(`cut-b${n}`);
        await broken.store.setJson(key, after);
        await broken.store.setJson(key, later);

        // У телефона нет локальной копии: порванный документ он принял бы за пустой.
        writesLeft = Infinity;
        local = phone;
        const seen = await (await session(`cut-c${n}`)).store.getJson(key);
        assert.ok([before, after, later].some(v => v.text === seen?.text), `обрыв после ${n} записей`);

        local = desktop;
        assert.deepEqual(await (await session(`cut-d${n}`)).store.getJson(key), later);
        local = phone;
        assert.deepEqual(await (await session(`cut-e${n}`)).store.getJson(key), later);
    }
});

test('досылка, чтение и запись одного ключа не обгоняют друг друга', async () => {
    local = new Map();
    writesLeft = Infinity;
    cloudFails = true;
    await (await session('q1')).store.setJson('race', { v: 'offline' });
    cloudFails = false;
    const { store } = await session('q2');
    await Promise.all([
        store.flushDirty(), store.getJson('race'), store.getJson('race'), store.setJson('race', { v: 'new' }),
    ]);
    assert.deepEqual(await store.getJson('race'), { v: 'new' });
    assert.deepEqual(await (await session('q3')).store.getJson('race'), { v: 'new' });
});

test('чужую незаконченную запись досылка не затирает', async () => {
    local = new Map();
    cloudFails = true;
    await (await session('f1')).store.setJson('foreign', { v: 'mine' });
    cloudFails = false;
    cloudData.set('foreign.n', '2/9999:zzz/');
    cloudData.set('foreign.0', 'x');
    const s = await session('f2');
    assert.deepEqual(await s.store.getJson('foreign'), { v: 'mine' });
    assert.equal(cloudData.get('foreign.n'), '2/9999:zzz/');
});

test('переполненный localStorage оставляет прежнюю целую версию и не удаляет облачную', async () => {
    local = new Map();
    const old = { text: 'г'.repeat(5000) };
    await (await session('l1')).store.setJson('full', old);
    cloudFails = true;
    const setItem = globalThis.localStorage.setItem;
    globalThis.localStorage.setItem = (k, v) => { if (k === 'full.b1') throw new Error('quota'); setItem(k, v); };
    await (await session('l2')).store.setJson('full', { text: 'д'.repeat(5000) });
    globalThis.localStorage.setItem = setItem;
    cloudFails = false;
    assert.deepEqual(await (await session('l3')).store.getJson('full'), old);
});

test('пустое облако не стирает локальные данные при досылке', async () => {
    // Запись прошлых версий webapp: есть только в зеркале, отметки нет.
    local = new Map([['legacy', JSON.stringify({ v: 1 })]]);
    cloudFails = true;
    await (await session('e1')).store.setJson('legacy', { v: 2 });
    cloudFails = false;
    assert.deepEqual(await (await session('e2')).store.getJson('legacy'), { v: 2 });
    local = new Map();
    assert.deepEqual(await (await session('e3')).store.getJson('legacy'), { v: 2 });
});

test('не записался заголовок поверх цельного документа – облачная копия цела', async () => {
    const old = JSON.stringify({ v: 'old' });
    local = new Map([['whole', old]]);
    cloudData.set('whole', old);
    cloudFails = true;
    const setItem = globalThis.localStorage.setItem;
    globalThis.localStorage.setItem = (k, v) => { if (k === 'whole.n') throw new Error('quota'); setItem(k, v); };
    await (await session('w1')).store.setJson('whole', { v: 'new' });
    globalThis.localStorage.setItem = setItem;
    assert.equal(local.get('whole'), old);
    cloudFails = false;
    assert.deepEqual(await (await session('w2')).store.getJson('whole'), { v: 'old' });
    local = new Map();
    assert.deepEqual(await (await session('w3')).store.getJson('whole'), { v: 'old' });
});

test('эмодзи на границе куска не рвётся', async () => {
    local = new Map();
    // JSON начинается с {"t":" – 6 знаков, эмодзи встаёт на 3499/3500.
    const doc = { t: 'а'.repeat(3493) + '\u{1F600}' + 'б'.repeat(4000) };
    await (await session('u1')).store.setJson('emoji', doc);
    for (const [k, v] of cloudData) if (k.startsWith('emoji.')) assert.ok(v.isWellFormed(), k);
    local = new Map();
    assert.deepEqual(await (await session('u2')).store.getJson('emoji'), doc);
});

test('победившая облачная версия читается, даже если не влезла в localStorage', async () => {
    local = new Map();
    await (await session('v1')).store.setJson('won', { v: 'base' });
    cloudFails = true;
    await (await session('v2')).store.setJson('won', { v: 'offline' });
    cloudFails = false;
    const desktop = local;
    local = new Map();
    await (await session('v3')).store.setJson('won', { v: 'phone' });
    local = desktop;
    const setItem = globalThis.localStorage.setItem;
    globalThis.localStorage.setItem = (k, v) => { if (k.startsWith('won.')) throw new Error('quota'); setItem(k, v); };
    const seen = await (await session('v4')).store.getJson('won');
    globalThis.localStorage.setItem = setItem;
    assert.deepEqual(seen, { v: 'phone' });
});

test('запись дошла до облака без ответа и не влезла в зеркало – старая копия её не затирает', async () => {
    local = new Map();
    await (await session('t1')).store.setJson('late', { v: 1 });
    const cs = globalThis.window.Telegram.WebApp.CloudStorage;
    const { setItem: cloudSet } = cs;
    cs.setItem = (k, v, cb) => { cloudData.set(k, v); cb(k === 'late.n' ? 'timeout' : null, true); };
    const { setItem } = globalThis.localStorage;
    globalThis.localStorage.setItem = (k, v) => { if (k.startsWith('late.')) throw new Error('quota'); setItem(k, v); };
    await (await session('t2')).store.setJson('late', { v: 2 });
    cs.setItem = cloudSet;
    globalThis.localStorage.setItem = setItem;
    assert.deepEqual(await (await session('t3')).store.getJson('late'), { v: 2 });
});

test('недописанные в localStorage куски убираются', async () => {
    local = new Map();
    const { setItem } = globalThis.localStorage;
    globalThis.localStorage.setItem = (k, v) => { if (k === 'part.2') throw new Error('quota'); setItem(k, v); };
    await (await session('p1')).store.setJson('part', { t: 'ж'.repeat(9000) });
    globalThis.localStorage.setItem = setItem;
    assert.deepEqual([...local.keys()].filter(k => k.startsWith('part')), []);
});
