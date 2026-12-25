// node --experimental-detect-module --test webapp/tests/
import { test } from 'node:test';
import assert from 'node:assert/strict';

const noop = () => {};
const onStorage = [];
globalThis.addEventListener = (type, fn) => { if (type === 'storage') onStorage.push(fn); };
const local = new Map();
globalThis.location = { search: '', pathname: '/', hash: '' };
globalThis.history = { replaceState: noop };
Object.defineProperty(globalThis, 'navigator', { value: { userAgent: 'smoke' }, configurable: true });
globalThis.localStorage = {
    getItem: (k) => local.get(k) ?? null,
    setItem: (k, v) => { local.set(k, String(v)); },
    removeItem: (k) => { local.delete(k); },
    get length() { return local.size; },
    key: (i) => [...local.keys()][i] ?? null,
};
const fail = (...args) => args.at(-1)('fail');
let cloudGet = fail;
const onWindow = {};
globalThis.window = {
    addEventListener: (type, fn) => { onWindow[type] = fn; },
    matchMedia: () => ({ matches: false }),
    Telegram: { WebApp: {
        initData: 'query_id=Z9_TEST_NONEXISTENT', initDataUnsafe: { user: { id: 1 } },
        CloudStorage: { getKeys: fail, getItems: fail, getItem: (...args) => cloudGet(...args), setItem: fail, removeItem: fail },
    } },
};
globalThis.self = globalThis;
globalThis.matchMedia = globalThis.window.matchMedia;
globalThis.document = { addEventListener: noop, querySelector: () => null, visibilityState: 'visible', location: globalThis.location };
const sent = [];
globalThis.fetch = async (_url, { body }) => { sent.push(...JSON.parse(body)); };
const { store } = await import('../js/cache.js');
const analytics = await import('../js/analytics.js');

// Первые два: дальше облако до конца файла считается недоступным.
test('отказ из другой вкладки, пришедший, пока облако читается, действует', async () => {
    const key = 'app.analytics.optOut.0';
    const slow = await import('../js/analytics.js?slow');
    let asked, answer;
    const reading = new Promise(res => { asked = res; });
    const answered = new Promise(res => { answer = res; });
    cloudGet = async (k, cb) => { asked(); await answered; cb(null, k === key ? 'false' : k === 'app.analytics.optOut.n' ? '1' : ''); };
    const ready = slow.initAnalytics();
    await reading;
    local.set('app.analytics.optOut.n', '1').set(key, 'true');
    await Promise.all(onStorage.map(fn => fn({ key })));
    answer();
    await ready;
    cloudGet = fail;
    assert.equal(slow.isShareAnalyticsEnabled(), false);
});

test('облако отказало уже после запуска: набранный текст перестаёт уходить', async (t) => {
    const late = await import('../js/analytics.js?late');
    t.after(() => late.setShareAnalytics(false));
    cloudGet = (k, cb) => cb(null, '');
    local.clear();
    await late.initAnalytics();
    assert.equal(late.mayLogInput(), true);
    late.event('nav_search_abandoned', null, { navQuery: 'тир', count: 1 });
    cloudGet = fail;
    await store.get('app.notes');
    await late.flush();
    assert.equal(late.mayLogInput(), false);
    assert.deepEqual(sent.splice(0).filter(e => e.name === 'nav_search_abandoned').map(e => e.extra), [{ count: 1 }]);
});

test('облако с возможным отказом не ответило, в зеркале разрешение: набранный текст не уходит, пока выбор не сделан здесь', async (t) => {
    t.after(() => analytics.setShareAnalytics(false));
    await store.setJson('app.analytics.optOut', false);   // разрешение осталось с прошлого запуска
    analytics.event('nav_search_abandoned', null, { navQuery: 'до запуска', count: 0 });
    await analytics.initAnalytics();
    analytics.event('nav_search_abandoned', null, { navQuery: 'тир', count: 1 });
    await analytics.flush();
    const searches = () => sent.splice(0).filter(e => e.name === 'nav_search_abandoned').map(e => e.extra);
    assert.deepEqual(searches(), [{ count: 0 }, { count: 1 }]);
    assert.equal(analytics.mayLogInput(), false);

    // Соседняя вкладка прочитала из облака старое разрешение и положила его в зеркало.
    await onStorage.at(-1)({ key: 'app.analytics.optOut.0' });
    assert.equal(analytics.isShareAnalyticsEnabled(), true);
    assert.equal(analytics.mayLogInput(), false);

    await analytics.setShareAnalytics(true);
    analytics.event('nav_search_abandoned', null, { navQuery: 'тир', count: 1 });
    await analytics.flush();
    assert.deepEqual(searches(), [{ navQuery: 'тир', count: 1 }]);
    assert.equal(analytics.mayLogInput(), true);
});

test('выбор, сделанный, пока облако читалось, запуск не отменяет', async (t) => {
    const again = await import('../js/analytics.js?again');
    t.after(() => again.setShareAnalytics(false));
    const ready = again.initAnalytics();
    again.setShareAnalytics(false);
    await Promise.all([ready, again.setShareAnalytics(true)]);
    assert.equal(again.isShareAnalyticsEnabled(), true);
    assert.equal(again.mayLogInput(), true);
});

test('старое разрешение из соседней вкладки, пришедшее до сбоя облака, запись текста не открывает', async (t) => {
    const early = await import('../js/analytics.js?early');
    t.after(() => early.setShareAnalytics(false));
    await store.setJson('app.analytics.optOut', false);
    const ready = early.initAnalytics();
    await Promise.all([onStorage.at(-1)({ key: 'app.analytics.optOut.0' }), ready]);
    assert.equal(early.isShareAnalyticsEnabled(), true);
    assert.equal(early.mayLogInput(), false);
});

test('без облака после отказа здесь или рядом включение из соседней вкладки запись текста не открывает', async (t) => {
    const key = 'app.analytics.optOut.0';
    const tab = await import('../js/analytics.js?tab');
    t.after(() => tab.setShareAnalytics(false));
    await tab.initAnalytics();
    const told = async (off) => { local.set(key, String(off)); await onStorage.at(-1)({ key }); };

    await tab.setShareAnalytics(false);
    await told(false);
    assert.equal(tab.isShareAnalyticsEnabled(), true);
    assert.equal(tab.mayLogInput(), false);

    await tab.setShareAnalytics(true);
    assert.equal(tab.mayLogInput(), true);
    await told(true);
    await told(false);
    assert.equal(tab.isShareAnalyticsEnabled(), true);
    assert.equal(tab.mayLogInput(), false);
});

test('в отчёт об ошибке не попадает набранное в навигаторе', async (t) => {
    const fourth = await import('../js/analytics.js?fourth');
    t.after(() => fourth.setShareAnalytics(false));
    await fourth.initAnalytics();
    await fourth.setShareAnalytics(true);
    sent.length = 0;
    globalThis.location.hash = '#/nav?from=ivan@mail.ru';
    onWindow.error({ error: new Error('__SMOKE__') });
    await fourth.flush();
    assert.deepEqual(sent.map(e => e.screen), ['#/nav']);
});
