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
// В новых Node есть настоящий Web Locks: тесты вмешиваются в операцию посередине, и вкладки ждали бы
// друг друга. С блокировкой – только внутри withLocks.
Object.defineProperty(globalThis, 'navigator', { value: {}, configurable: true });
globalThis.localStorage = {
    getItem: (k) => local.get(k) ?? null,
    setItem: (k, v) => { local.set(k, String(v)); },
    removeItem: (k) => { local.delete(k); },
    get length() { return local.size; },
    key: (i) => [...local.keys()][i] ?? null,
};
globalThis.window = {
    Telegram: {
        WebApp: {
            initData: 'query_id=Z9_TEST_NONEXISTENT',
            initDataUnsafe: { user: { id: 1 } },
            CloudStorage: {
                getKeys: (cb) => cb(null, [...cloudData.keys()]),
                getItems: (ks, cb) => cb(null, Object.fromEntries(ks.map(k => [k, cloudData.get(k) ?? '']))),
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

test('страницу закрыли между отметкой и зеркалом – дошедший до облака документ не удаляется', async () => {
    cloudData.clear();
    local.clear();
    const s1 = await session('lost1');
    const cs = globalThis.window.Telegram.WebApp.CloudStorage;
    const { setItem } = cs;
    // Облако запись приняло, ответ потерялся.
    cs.setItem = (k, v, cb) => { cloudData.set(k, v); cb(k.endsWith('.n') ? 'fail' : null, true); };
    await s1.store.setJson('lost', [1]);
    cs.setItem = setItem;
    for (const k of [...local.keys()]) if (k.startsWith('lost')) local.delete(k);

    assert.deepEqual(await (await session('lost2')).store.getJson('lost'), [1]);
    assert.equal(cloudData.get('lost.0'), '[1]');
});

test('другое устройство переключило заголовок во время короткой записи – читается записанное последним', async () => {
    cloudData.clear();
    local.clear();
    const { store } = await session('head1');
    await store.setJson('head', [1]);
    const cs = globalThis.window.Telegram.WebApp.CloudStorage;
    const { setItem } = cs;
    cs.setItem = (k, v, cb) => {
        if (k === 'head.0') cloudData.set('head.n', '2/x/abcdefghijkl');
        setItem(k, v, cb);
    };
    try { await store.setJson('head', [2]); } finally { cs.setItem = setItem; }
    local.clear();
    assert.deepEqual(await (await session('head2')).store.getJson('head'), [2]);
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
    cloudData.set([...cloudData.keys()].find(k => /^mix\..*-0$/.test(k)), JSON.stringify(b).slice(0, 3500));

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
    globalThis.localStorage.setItem = (k, v) => { if (/^full\..*-1$/.test(k)) throw new Error('quota'); setItem(k, v); };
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
    cs.setItem = (k, v, cb) => { cloudData.set(k, v); cb(k === 'late.0' ? 'timeout' : null, true); };
    const { setItem } = globalThis.localStorage;
    globalThis.localStorage.setItem = (k, v) => { if (k.startsWith('late.')) throw new Error('quota'); setItem(k, v); };
    await (await session('t2')).store.setJson('late', { v: 2 });
    cs.setItem = cloudSet;
    globalThis.localStorage.setItem = setItem;
    assert.deepEqual(await (await session('t3')).store.getJson('late'), { v: 2 });
});

test('страницу закрыли до записи зеркала – прежняя копия не откатывает дошедшую до облака версию', async () => {
    local = new Map();
    await (await session('back1')).store.setJson('back', { v: 1 });
    const mirror = new Map([...local].filter(([k]) => k.startsWith('back')));
    const cs = globalThis.window.Telegram.WebApp.CloudStorage;
    const { setItem } = cs;
    cs.setItem = (k, v, cb) => { cloudData.set(k, v); cb(k === 'back.0' ? 'timeout' : null, true); };
    await (await session('back2')).store.setJson('back', { v: 2 });
    cs.setItem = setItem;
    for (const [k, v] of mirror) local.set(k, v);
    assert.deepEqual(await (await session('back3')).store.getJson('back'), { v: 2 });
    assert.equal(cloudData.get('back.0'), JSON.stringify({ v: 2 }));
});

/** Офлайн сохранено `v: 'b'` поверх облачного `v: 'a'`, следующая запись оборвалась до зеркала. */
async function interruptedNext(name, reached) {
    local = new Map();
    cloudFails = false;
    await (await session(`${name}1`)).store.setJson(name, { v: 'a' });
    cloudFails = true;
    await (await session(`${name}2`)).store.setJson(name, { v: 'b' });
    const mirror = new Map([...local].filter(([k]) => k.startsWith(name)));
    cloudFails = false;
    const next = (await session(`${name}3`)).store;
    if (reached) {
        const cs = globalThis.window.Telegram.WebApp.CloudStorage;
        const { setItem } = cs;
        cs.setItem = (k, v, cb) => { cloudData.set(k, v); cb('timeout'); };
        await next.setJson(name, { v: 'c' });
        cs.setItem = setItem;
    } else {
        cloudFails = true;
        await next.setJson(name, { v: 'c' });
        cloudFails = false;
    }
    for (const [k, v] of mirror) local.set(k, v);
    return (await session(`${name}4`)).store.getJson(name);
}

test('следующая запись оборвалась до зеркала – прежняя офлайн-правка досылается', async () => {
    assert.deepEqual(await interruptedNext('chain', false), { v: 'b' });
    assert.equal(cloudData.get('chain.0'), JSON.stringify({ v: 'b' }));
});

test('следующая запись дошла до облака и оборвалась до зеркала – прежняя её не откатывает', async () => {
    assert.deepEqual(await interruptedNext('landed', true), { v: 'c' });
    assert.equal(cloudData.get('landed.0'), JSON.stringify({ v: 'c' }));
});

test('отметка о досылке не поместилась – запись не подтверждается и зеркало прежнее', async () => {
    local = new Map();
    await (await session('nomark1')).store.setJson('nomark', { v: 'a' });
    cloudFails = true;
    const { setItem } = globalThis.localStorage;
    globalThis.localStorage.setItem = (k, v) => { if (k === 'app.cloudDirty.nomark') throw new Error('quota'); setItem(k, v); };
    assert.equal(await (await session('nomark2')).store.setJson('nomark', { v: 'b' }), false);
    globalThis.localStorage.setItem = setItem;
    assert.equal(local.get('nomark.0'), JSON.stringify({ v: 'a' }));
    cloudFails = false;
});

test('другая вкладка записала новее, пока шла досылка, – её отметка остаётся', async () => {
    local = new Map();
    await (await session('tabs1')).store.setJson('tabs', { v: 'a' });
    cloudFails = true;
    await (await session('tabs2')).store.setJson('tabs', { v: 'b' });
    const theirs = (await session('tabs3')).store;
    // Вторая вкладка без облака: свой экземпляр уже считает его мёртвым.
    await theirs.getJson('tabs');
    cloudFails = false;
    const cs = globalThis.window.Telegram.WebApp.CloudStorage;
    const { setItem } = cs;
    cs.setItem = (k, v, cb) => theirs.setJson('tabs', { v: 'c' }).then(() => setItem(k, v, cb));
    await (await session('tabs4')).store.flushDirty();
    cs.setItem = setItem;
    assert.deepEqual(await (await session('tabs5')).store.getJson('tabs'), { v: 'c' });
    assert.equal(cloudData.get('tabs.0'), JSON.stringify({ v: 'c' }));
});

test('другая вкладка записала новее, пока досылка читала облако, – её версия доходит до облака', async () => {
    const cs = globalThis.window.Telegram.WebApp.CloudStorage;
    // Чтение облака и уборка брошенных кусков – оба ожидания до записи.
    for (const method of ['getItem', 'getKeys']) {
        local = new Map();
        const key = `early${method}`;
        await (await session(`${key}1`)).store.setJson(key, { v: 'a' });
        cloudFails = true;
        await (await session(`${key}2`)).store.setJson(key, { v: 'b' });
        const theirs = (await session(`${key}3`)).store;
        await theirs.getJson(key);
        cloudFails = false;
        const real = cs[method];
        // Один раз: повторная запись вернула бы отметку, стёртую досылкой.
        cs[method] = (...args) => {
            cs[method] = real;
            theirs.setJson(key, { v: 'c' }).then(() => real(...args));
        };
        await (await session(`${key}4`)).store.flushDirty();
        assert.deepEqual(await (await session(`${key}5`)).store.getJson(key), { v: 'c' }, method);
        assert.equal(cloudData.get(`${key}.0`), JSON.stringify({ v: 'c' }), method);
    }
});

test('победило облако, а другая вкладка тем временем отметила свою правку, – отметка остаётся', async () => {
    local = new Map();
    await (await session('beaten1')).store.setJson('beaten', { v: 'a' });
    cloudFails = true;
    await (await session('beaten2')).store.setJson('beaten', { v: 'b' });
    cloudFails = false;
    cloudData.set('beaten.0', JSON.stringify({ v: 'remote' }));
    const theirs = { bases: ['z'], json: true, doc: 'z' };
    const { setItem } = globalThis.localStorage;
    // Заголовок – последняя запись зеркала.
    globalThis.localStorage.setItem = (k, v) => {
        setItem(k, v);
        if (k === 'beaten.n') setItem('app.cloudDirty.beaten', JSON.stringify(theirs));
    };
    await (await session('beaten3')).store.flushDirty();
    globalThis.localStorage.setItem = setItem;
    assert.equal(local.get('beaten.0'), JSON.stringify({ v: 'remote' }));
    assert.deepEqual(JSON.parse(local.get('app.cloudDirty.beaten')), theirs);
    local = new Map();
});

/** Отпечаток документа из cache.js без длины. */
const print7 = doc => ([...doc].reduce((h, c) => (Math.imul(h, 33) ^ c.charCodeAt(0)) >>> 0, 5381)).toString(36);

/** Web Locks без самих вкладок: очередь по имени и отмена ожидания. */
function fakeLocks() {
    const tails = new Map();
    return {
        request(name, { signal }, fn) {
            const before = tails.get(name) || Promise.resolve();
            const run = Promise.race([before, new Promise((_, no) => signal.addEventListener('abort', () => no(signal.reason)))]).then(fn);
            tails.set(name, Promise.allSettled([before, run]));
            return run;
        },
    };
}

async function withLocks(run) {
    navigator.locks = fakeLocks();
    try { await run(); } finally { delete navigator.locks; }
}

test('вкладка сохранила новее, пока другая читала облако, – зеркало не откатывается, офлайн-правка доходит', () => withLocks(async () => {
    local = new Map();
    const theirs = (await session('locks1')).store;
    await theirs.setJson('locks', { v: 'a' });
    const cs = globalThis.window.Telegram.WebApp.CloudStorage;
    const { getItem } = cs;
    let saved;
    // Прочитали прежнюю версию, и до ответа другая вкладка начала запись.
    cs.getItem = (k, cb) => {
        if (k !== 'locks.0') return getItem(k, cb);
        cs.getItem = getItem;
        getItem(k, (e, v) => {
            saved = theirs.setJson('locks', { v: 'c' });
            setTimeout(() => cb(e, v), 20);
        });
    };
    const ours = (await session('locks2')).store;
    await ours.getJson('locks');
    await saved;
    assert.equal(local.get('locks.0'), JSON.stringify({ v: 'c' }));

    cloudFails = true;
    await (await session('locks3')).store.setJson('locks', { v: 'd' });
    cloudFails = false;
    assert.deepEqual(await (await session('locks4')).store.getJson('locks'), { v: 'd' });
}));

test('блокировку держит уснувшая вкладка – чтение и запись идут без неё', () => withLocks(async () => {
    local = new Map();
    navigator.locks.request('madieasy.asleep', { signal: new AbortController().signal }, () => new Promise(() => {}));
    const { store } = await session('asleep1');
    await store.setJson('asleep', { v: 1 });
    assert.deepEqual(await store.getJson('asleep'), { v: 1 });
}));

test('сохранение не снимает отметку, которую другая вкладка поставила во время записи', async () => {
    local = new Map();
    const { store } = await session('saving1');
    const theirs = { bases: ['z'], json: true, doc: 'z' };
    const cs = globalThis.window.Telegram.WebApp.CloudStorage;
    const { setItem } = cs;
    cs.setItem = (k, v, cb) => { local.set('app.cloudDirty.saving', JSON.stringify(theirs)); setItem(k, v, cb); };
    await store.setJson('saving', { v: 1 });
    cs.setItem = setItem;
    // Записанная сейчас версия – не чужая: правка другой вкладки дошлётся поверх неё.
    assert.deepEqual(JSON.parse(local.get('app.cloudDirty.saving')), { ...theirs, bases: ['z', '7:' + print7('{"v":1}')] });
    local = new Map();
});

test('без блокировок: пока вкладка читала облако, другая записала правку офлайн, – правка остаётся и доходит', async () => {
    local = new Map();
    const ours = (await session('reading1')).store;
    await ours.setJson('reading', { v: 'a' });
    cloudFails = true;
    const theirs = (await session('reading2')).store;
    await theirs.getJson('reading');
    cloudFails = false;
    const cs = globalThis.window.Telegram.WebApp.CloudStorage;
    const { getItem } = cs;
    cs.getItem = (...args) => { cs.getItem = getItem; theirs.setJson('reading', { v: 'b' }).then(() => getItem(...args)); };
    assert.deepEqual(await ours.getJson('reading'), { v: 'b' });
    assert.deepEqual(await (await session('reading3')).store.getJson('reading'), { v: 'b' });
    assert.equal(cloudData.get('reading.0'), JSON.stringify({ v: 'b' }));
});

test('короткий документ не поместился в localStorage – прежний остаётся целым', async () => {
    local = new Map();
    cloudFails = true;
    await (await session('keep1')).store.setJson('keep', { v: 1 });
    const { setItem } = globalThis.localStorage;
    globalThis.localStorage.setItem = (k, v) => { if (k === 'keep.0') throw new Error('quota'); setItem(k, v); };
    await (await session('keep2')).store.setJson('keep', { v: 2 });
    globalThis.localStorage.setItem = setItem;
    assert.deepEqual(await (await session('keep3')).store.getJson('keep'), { v: 1 });
    cloudFails = false;
});

test('недописанные в localStorage куски убираются', async () => {
    local = new Map();
    const { setItem } = globalThis.localStorage;
    globalThis.localStorage.setItem = (k, v) => { if (/^part\..*-2$/.test(k)) throw new Error('quota'); setItem(k, v); };
    await (await session('p1')).store.setJson('part', { t: 'ж'.repeat(9000) });
    globalThis.localStorage.setItem = setItem;
    assert.deepEqual([...local.keys()].filter(k => k.startsWith('part')), []);
});

test('короткий документ остаётся читаемым для прежней версии webapp', async () => {
    local = new Map();
    const { store } = await session('o1');
    for (const v of [1, 2, 3]) await store.setJson('short', { v });
    assert.equal(parseInt(cloudData.get('short.n'), 10), 1);
    assert.equal(cloudData.get('short.0'), JSON.stringify({ v: 3 }));
});

test('уборка одного устройства не удаляет записанное другим', async () => {
    const doc = (c) => ({ t: c.repeat(5000) });
    const cs = globalThis.window.Telegram.WebApp.CloudStorage;
    const { removeItem } = cs;
    const phone = new Map();
    const desktop = new Map();
    local = phone;
    await (await session('g0')).store.setJson('pair', doc('0'));
    const a = await session('g1');
    // Телефон опубликовал версию и застрял на уборке, десктоп за это время записал две свои.
    let nested = false;
    cs.removeItem = (k, cb) => {
        if (nested) return removeItem(k, cb);
        nested = true;
        (async () => {
            local = desktop;
            const b = await session('g2');
            await b.store.setJson('pair', doc('1'));
            await b.store.setJson('pair', doc('2'));
            local = phone;
            removeItem(k, cb);
        })();
    };
    await a.store.setJson('pair', doc('3'));
    cs.removeItem = removeItem;
    local = new Map();
    assert.deepEqual(await (await session('g3')).store.getJson('pair'), doc('2'));
});

/** Выполняет `fn`, будто прошло `ms`. */
async function later(ms, fn) {
    const now = Date.now;
    Date.now = () => now() + ms;
    try { return await fn(); } finally { Date.now = now; }
}
const DAY = 86_400_000;

test('брошенные куски убираются через сутки по своим часам, свежие и нужные остаются', async () => {
    local = new Map();
    const { store } = await session('s1');
    await store.setJson('sweep', { t: 'и'.repeat(5000) });
    // Имя «двухлетней давности»: часы записавшего устройства отстают, запись может ещё идти.
    const slow = (Date.now() - 700 * DAY).toString(36) + 'aaaa';
    cloudData.set(`sweep.${slow}-0`, 'x');
    cloudData.set(`nohead.${slow}-0`, 'x');
    await store.flushDirty();
    assert.equal(cloudData.has(`sweep.${slow}-0`), true);

    await later(2 * DAY, async () => {
        const fresh = Date.now().toString(36) + 'bbbb';
        cloudData.set(`sweep.${fresh}-0`, 'x');
        const s2 = (await session('s2')).store;
        await s2.flushDirty();
        assert.equal(cloudData.has(`sweep.${slow}-0`), false);
        assert.equal(cloudData.has(`nohead.${slow}-0`), false);
        assert.equal(cloudData.has(`sweep.${fresh}-0`), true);
        assert.deepEqual(await s2.getJson('sweep'), { t: 'и'.repeat(5000) });
    });
});

test('брошенные куски заняли все ключи облака – досылка их убирает и проходит', async () => {
    local = new Map();
    cloudData.clear();
    const gen = Date.now().toString(36) + 'aaaa';
    for (let i = 0; i < 5; i++) cloudData.set(`lost.${gen}-${i}`, 'x');
    await (await session('full1')).store.flushDirty();
    cloudFails = true;
    await (await session('full2')).store.setJson('quota', { v: 1 });
    cloudFails = false;

    const cs = globalThis.window.Telegram.WebApp.CloudStorage;
    const setItem = cs.setItem;
    cs.setItem = (k, v, cb) => (!cloudData.has(k) && cloudData.size >= 5 ? cb('quota') : setItem(k, v, cb));
    try {
        await later(2 * DAY, async () => {
            assert.deepEqual(await (await session('full3')).store.getJson('quota'), { v: 1 });
        });
    } finally { cs.setItem = setItem; }
    assert.equal(cloudData.get('quota.0'), '{"v":1}');
});

test('запуск без данных аккаунта не меняет копию другого аккаунта', async () => {
    local = new Map();
    const app = globalThis.window.Telegram.WebApp;
    const { user } = app.initDataUnsafe;
    await (await session('owner1')).store.setJson('own', { v: 'first' });
    delete app.initDataUnsafe.user;
    const guest = (await session('owner2')).store;
    await guest.setJson('own', { v: 'guest' });
    app.initDataUnsafe.user = user;
    assert.equal(local.get('own.0'), '{"v":"first"}');
    assert.equal(local.get('anon.own.0'), '{"v":"guest"}');
});

test('запись, проспавшая больше часа, не публикует заголовок на убранные куски', async () => {
    cloudData.clear();
    local = new Map();
    const a = await session('nap1');
    const long = v => ({ v, t: 'и'.repeat(5000) });
    await a.store.setJson('nap', long(1));
    const cs = globalThis.window.Telegram.WebApp.CloudStorage;
    const { setItem } = cs;
    const now = Date.now;
    // Страница заснула после первого куска.
    cs.setItem = (k, v, cb) => { Date.now = () => now() + 2 * DAY; setItem(k, v, cb); };
    try { assert.equal(await a.store.setJson('nap', long(2)), true); } finally { cs.setItem = setItem; Date.now = now; }
    const phone = local;
    local = new Map();
    assert.deepEqual(await (await session('nap2')).store.getJson('nap'), long(1));
    // Правка цела на устройстве и уходит в следующий раз.
    local = phone;
    assert.deepEqual(await (await session('nap3')).store.getJson('nap'), long(2));
});

test('удаление не стирает документ, который другое устройство записало следом', async () => {
    cloudData.clear();
    const phone = local = new Map();
    const a = await session('rm1');
    await a.store.setJson('short', { v: 1 });
    const cs = globalThis.window.Telegram.WebApp.CloudStorage;
    const { removeItem } = cs;
    let raced = false;
    // Сразу после того, как телефон снял заголовок, пишет другое устройство.
    cs.removeItem = (k, cb) => removeItem(k, async (err, ok) => {
        if (k === 'short.n' && !raced) {
            raced = true;
            local = new Map();
            await (await session('rm2')).store.setJson('short', { v: 2 });
            local = phone;
        }
        cb(err, ok);
    });
    await a.store.remove('short');
    cs.removeItem = removeItem;
    assert.equal(raced, true);
    local = new Map();
    assert.deepEqual(await (await session('rm3')).store.getJson('short'), { v: 2 });
});

test('удаление без облака отличается от отсутствия копии: старт его не ждёт', async () => {
    local = new Map();
    cloudFails = false;
    await (await session('del1')).store.setJson('colors', { v: 1 });
    cloudFails = true;
    const { store } = await session('del2');
    await store.remove('colors');
    assert.equal(await store.localJson('colors'), null);
    assert.equal(await store.localJson('unknown'), undefined);
    cloudFails = false;
});

test('офлайн-правка одного аккаунта не уходит в облако другого', async () => {
    local = new Map();
    const user = globalThis.window.Telegram.WebApp.initDataUnsafe.user;
    cloudFails = true;
    await (await session('acc1')).store.setJson('private', { v: 'first' });
    cloudFails = false;
    user.id = 2;
    const other = await session('acc2');
    await other.store.flushDirty();
    assert.equal(await other.store.getJson('private'), null);
    assert.equal(cloudData.has('private.0'), false);
    user.id = 1;
    assert.deepEqual(await (await session('acc3')).store.getJson('private'), { v: 'first' });
});

/** Пока идёт `run`, облако принимает вызовы, но не отвечает и ничего не сохраняет. */
async function silentCloud(run) {
    const cs = globalThis.window.Telegram.WebApp.CloudStorage;
    const real = { ...cs };
    for (const method of Object.keys(cs)) cs[method] = () => {};
    try { return await run(); } finally { Object.assign(cs, real); }
}
const tick = () => new Promise(done => setTimeout(done, 20));

test('облако не ответило, а страницу уже закрыли – следующий запуск видит новое и досылает его', async () => {
    cloudData.clear();
    local = new Map();
    const { store } = await session('slow1');
    await store.setJson('slow', { v: 'old' });
    await silentCloud(async () => {
        // Первая запись ждёт облако, вторая сделана следом. Ответа не дождались.
        store.setJson('slow', { v: 'new' });
        store.setJson('slow', { v: 'newest' });
        await tick();
        assert.deepEqual(await (await session('slow2')).store.localJson('slow'), { v: 'newest' });
    });
    assert.equal(cloudData.get('slow.0'), JSON.stringify({ v: 'old' }));
    assert.deepEqual(await (await session('slow3')).store.getJson('slow'), { v: 'newest' });
    assert.equal(cloudData.get('slow.0'), JSON.stringify({ v: 'newest' }));
});

test('правка во время медленного чтения облака не ждёт его и не откатывается прочитанным', async () => {
    cloudData.clear();
    local = new Map();
    const { store } = await session('read1');
    await store.setJson('slowread', { v: 'old' });
    const cs = globalThis.window.Telegram.WebApp.CloudStorage;
    const { getItem } = cs;
    let answer;
    cs.getItem = (k, cb) => { cs.getItem = getItem; answer = () => getItem(k, cb); };
    const reading = store.getJson('slowread');
    await tick();
    const saving = store.setJson('slowread', { v: 'new' });
    await tick();
    assert.equal(local.get('slowread.0'), JSON.stringify({ v: 'new' }));
    answer();
    assert.deepEqual(await reading, { v: 'new' });
    assert.equal(await saving, true);
    assert.equal(cloudData.get('slowread.0'), JSON.stringify({ v: 'new' }));
    assert.equal(local.has('app.cloudDirty.slowread'), false);
});

test('облако приняло, а на устройстве не поместилось – старой копии не остаётся', async () => {
    cloudData.clear();
    local = new Map();
    const { store } = await session('stale1');
    await store.setJson('stale', { v: 1 });
    const { setItem } = globalThis.localStorage;
    globalThis.localStorage.setItem = (k, v) => { if (k.startsWith('stale.')) throw new Error('quota'); setItem(k, v); };
    assert.equal(await store.setJson('stale', { v: 2 }), true);
    globalThis.localStorage.setItem = setItem;
    assert.equal(await store.localJson('stale'), undefined);
    assert.deepEqual(await store.getJson('stale'), { v: 2 });
});

test('две быстрые правки заметок: первая не поместилась и ждёт облако – вторая её не теряет', async () => {
    cloudData.clear();
    local = new Map();
    const { bootNotesPins, saveNote, notesAtom } = await import('../js/notes-pins.js');
    const note = (subject) => ({ owner: 'g:1бИТС1', subject, dayOfWeek: 1, date: '', text: subject });
    const seen = () => notesAtom.get().map(n => n.subject);
    await bootNotesPins();
    await saveNote(note('A'));
    const cs = globalThis.window.Telegram.WebApp.CloudStorage;
    const { setItem: cloudSet } = cs;
    const { setItem } = globalThis.localStorage;
    cs.setItem = (...args) => setTimeout(() => cloudSet(...args), 30);
    globalThis.localStorage.setItem = (k, v) => { if (k.startsWith('app.lessonNotes')) throw new Error('quota'); setItem(k, v); };
    try {
        const first = saveNote(note('C'));
        await tick();
        await Promise.all([first, saveNote(note('D'))]);
    } finally { cs.setItem = cloudSet; globalThis.localStorage.setItem = setItem; }
    assert.deepEqual(seen(), ['A', 'C', 'D']);
    assert.deepEqual(JSON.parse(cloudData.get('app.lessonNotes.0')).map(n => n.subject), ['A', 'C', 'D']);
});

test('заметка ещё едет в облако, а другая вкладка её удалила – она не возвращается', async () => {
    const { saveNote, notesAtom } = await import('../js/notes-pins.js');
    const note = (subject) => ({ owner: 'g:1бИТС1', subject, dayOfWeek: 2, date: '', text: subject });
    const seen = () => notesAtom.get().filter(n => n.dayOfWeek === 2).map(n => n.subject);
    const cs = globalThis.window.Telegram.WebApp.CloudStorage;
    const { setItem } = cs;
    cs.setItem = (...args) => setTimeout(() => setItem(...args), 40);
    try {
        const saving = saveNote(note('X'));
        await tick();
        // Правка другой вкладки: её отметка и копия без X.
        const other = (await session('tab-del')).store;
        const removing = other.updateJson('app.lessonNotes', list => list.filter(n => n.subject !== 'X'));
        await tick();
        await Promise.all([saveNote(note('Y')), saving, removing]);
    } finally { cs.setItem = setItem; }
    assert.deepEqual(seen(), ['Y']);
});

test('две вкладки пишут без облака разные документы – доходят оба', async () => {
    cloudData.clear();
    local = new Map();
    cloudFails = true;
    await (await session('pair1')).store.setJson('second', [2]);
    // Вторая вкладка записала своё, когда первая уже решила, что класть в отметку.
    const theirs = [...local];
    local.clear();
    const { setItem } = globalThis.localStorage;
    globalThis.localStorage.setItem = (k, v) => {
        if (k.startsWith('app.cloudDirty')) for (const [x, y] of theirs.splice(0)) setItem(x, y);
        setItem(k, v);
    };
    await (await session('pair2')).store.setJson('first', [1]);
    globalThis.localStorage.setItem = setItem;
    cloudFails = false;
    await (await session('pair3')).store.flushDirty();
    assert.deepEqual([cloudData.get('first.0'), cloudData.get('second.0')], ['[1]', '[2]']);
});

test('облако отказало на избранных группах – личные записи по-прежнему уходят в облако', async () => {
    const cs = globalThis.window.Telegram.WebApp.CloudStorage;
    const { getItem, setItem } = cs;
    const favorite = k => k.startsWith('app.favoriteGroups');
    for (const broken of ['getItem', 'setItem']) {
        cloudData.clear();
        local = new Map();
        const { store } = await session(`favorites-${broken}`);
        let refusals = 0;
        if (broken === 'getItem') cs.getItem = (k, cb) => (favorite(k) ? (refusals++, cb('fail')) : getItem(k, cb));
        else cs.setItem = (k, v, cb) => (favorite(k) ? (refusals++, cb('fail')) : setItem(k, v, cb));
        try {
            assert.deepEqual(await store.getJson('app.favoriteGroups', []), []);
            await store.setJson('app.favoriteGroups', ['1бАБ1']);
            await store.setJson('app.lessonNotes', ['заметка']);
            assert.equal(cloudData.get('app.lessonNotes.0'), '["заметка"]', broken);
            assert.equal(store.cloudLost(), false);
            // Само избранное до следующего запуска живёт на устройстве и облако больше не ждёт.
            assert.deepEqual(await store.getJson('app.favoriteGroups', []), ['1бАБ1']);
            assert.equal(refusals, 1);
        } finally { Object.assign(cs, { getItem, setItem }); }
        await (await session(`favorites-${broken}-next`)).store.flushDirty();
        assert.equal(cloudData.get('app.favoriteGroups.0'), '["1бАБ1"]');
    }
});

for (const full of [false, true]) test(`правка дошла до облака, пока другая вкладка читала прежнее, – зеркало не откатывается${full ? ', даже если хранилище полно' : ''}`, async () => {
    const cs = globalThis.window.Telegram.WebApp.CloudStorage;
    const { getItem } = cs;
    cloudFails = false;
    cloudData.clear();
    local = new Map();
    const writer = await session(`stale-read-writer-${full}`);
    await writer.store.setJson('app.analytics.optOut', false);
    const reader = await session(`stale-read-reader-${full}`);
    const { setItem } = globalThis.localStorage;
    // Номер правки влезает только на место снятой отметки.
    if (full) globalThis.localStorage.setItem = (k, v) => {
        if (k.startsWith('app.cloudEdit') && [...local.keys()].some(x => x.startsWith('app.cloudDirty'))) throw new Error('quota');
        setItem(k, v);
    };
    let once = true;
    cs.getItem = async (k, cb) => {
        const old = cloudData.get(k) ?? '';
        if (k === 'app.analytics.optOut.0' && once) {
            once = false;
            await writer.store.setJson('app.analytics.optOut', true);
        }
        cb(null, old);
    };
    try {
        assert.equal(await reader.store.getJson('app.analytics.optOut'), true);
    } finally { cs.getItem = getItem; globalThis.localStorage.setItem = setItem; }
    assert.equal(local.get('app.analytics.optOut.0'), 'true');
    assert.equal(cloudData.get('app.analytics.optOut.0'), 'true');
});

for (const mirrored of [true, false]) test(`отметка не поместилась${mirrored ? '' : ', и сама правка тоже'}, – начатое раньше чтение прежнее не возвращает`, async () => {
    const cs = globalThis.window.Telegram.WebApp.CloudStorage;
    const { getItem } = cs;
    const { setItem } = globalThis.localStorage;
    cloudFails = false;
    cloudData.clear();
    local = new Map();
    const writer = await session(`no-mark-writer-${mirrored}`);
    await writer.store.setJson('full', 'A');
    const reader = await session(`no-mark-reader-${mirrored}`);
    let once = true;
    cs.getItem = async (k, cb) => {
        const old = cloudData.get(k) ?? '';
        if (k === 'full.0' && once) {
            once = false;
            globalThis.localStorage.setItem = (x, v) => {
                if (x.startsWith('app.cloudDirty') || (!mirrored && x.startsWith('full'))) throw new Error('quota');
                setItem(x, v);
            };
            await writer.store.setJson('full', 'B');
        }
        cb(null, old);
    };
    try {
        assert.equal(await reader.store.getJson('full'), 'B');
    } finally { cs.getItem = getItem; globalThis.localStorage.setItem = setItem; }
    // Без заголовка копии на устройстве нет, даже если кусок остался.
    assert.equal(local.has('full.n') ? local.get('full.0') : null, mirrored ? '"B"' : null);
    assert.equal(cloudData.get('full.0'), '"B"');
});

test('места хватает на что-то одно – на устройстве остаётся сама правка, а не её номер', async () => {
    const { setItem } = globalThis.localStorage;
    cloudFails = false;
    cloudData.clear();
    local = new Map();
    const s = await session('tight');
    globalThis.localStorage.setItem = (k, v) => {
        if (k.startsWith('app.cloudDirty') || local.has('app.cloudEdit.app.analytics.optOut')) throw new Error('quota');
        setItem(k, v);
    };
    try { await s.store.setJson('app.analytics.optOut', true); } finally { globalThis.localStorage.setItem = setItem; }
    cloudFails = true;
    assert.equal(await (await session('tight-next')).store.getJson('app.analytics.optOut'), true);
});

test('зеркало обновило другое чтение, а не правка, – побеждает прочитанное из облака', async () => {
    const cs = globalThis.window.Telegram.WebApp.CloudStorage;
    const { getItem } = cs;
    cloudFails = false;
    cloudData.clear();
    local = new Map();
    const slow = await session('two-reads-slow');
    await slow.store.setJson('two', 'A');
    const other = await session('two-reads-other');
    let once = true;
    cs.getItem = async (k, cb) => {
        if (k === 'two.0' && once) {
            once = false;
            cloudData.set(k, '"B"');
            assert.equal(await other.store.getJson('two'), 'B');
            cloudData.set(k, '"C"');
        }
        cb(null, cloudData.get(k) ?? '');
    };
    try {
        assert.equal(await slow.store.getJson('two'), 'C');
    } finally { cs.getItem = getItem; }
    assert.equal(local.get('two.0'), '"C"');
});

test('отказ от статистики, сделанный офлайн, сильнее разрешения из облака, а разрешение – нет', async () => {
    for (const optOut of [true, false]) {
        cloudData.clear();
        local = new Map();
        cloudFails = false;
        // Другое устройство сохранило обратное, здесь этого ещё не видели.
        await (await session(`opt-out-other-${optOut}`)).store.setJson('app.analytics.optOut', !optOut);
        local = new Map();
        cloudFails = true;
        await (await session(`opt-out-offline-${optOut}`)).store.setJson('app.analytics.optOut', optOut);
        cloudFails = false;
        const next = await session(`opt-out-next-${optOut}`);
        assert.equal(await next.store.getJson('app.analytics.optOut'), true);
        assert.equal(cloudData.get('app.analytics.optOut.0'), 'true');
    }
});
