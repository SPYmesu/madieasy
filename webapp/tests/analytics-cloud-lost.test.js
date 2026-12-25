// node --experimental-detect-module --test webapp/tests/
import { test } from 'node:test';
import assert from 'node:assert/strict';

const noop = () => {};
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
globalThis.window = {
    addEventListener: noop,
    matchMedia: () => ({ matches: false }),
    Telegram: { WebApp: {
        initData: 'query_id=Z9_TEST_NONEXISTENT', initDataUnsafe: { user: { id: 1 } },
        CloudStorage: { getKeys: fail, getItems: fail, getItem: fail, setItem: fail, removeItem: fail },
    } },
};
globalThis.self = globalThis;
globalThis.matchMedia = globalThis.window.matchMedia;
globalThis.document = { addEventListener: noop, querySelector: () => null, visibilityState: 'visible', location: globalThis.location };
const sent = [];
globalThis.fetch = async (_url, { body }) => { sent.push(...JSON.parse(body)); };
const { store } = await import('../js/cache.js');
await store.setJson('app.analytics.optOut', false);   // разрешение осталось с прошлого запуска
const analytics = await import('../js/analytics.js');

test('облако с возможным отказом не ответило, в зеркале разрешение: набранный текст не уходит, пока выбор не сделан здесь', async (t) => {
    t.after(() => analytics.setShareAnalytics(false));
    analytics.event('nav_search_abandoned', null, { navQuery: 'до запуска', count: 0 });
    await analytics.initAnalytics();
    analytics.event('nav_search_abandoned', null, { navQuery: 'тир', count: 1 });
    await analytics.flush();
    const searches = () => sent.splice(0).filter(e => e.name === 'nav_search_abandoned').map(e => e.extra);
    assert.deepEqual(searches(), [{ count: 0 }, { count: 1 }]);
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
