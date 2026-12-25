// node --experimental-detect-module --test webapp/tests/
import { test } from 'node:test';
import assert from 'node:assert/strict';

const local = new Map();
let onSet = null;             // вмешаться ровно во время записи настройки
let onStorage = null;
const noop = () => {};
globalThis.location = { search: '', pathname: '/', hash: '' };
globalThis.history = { replaceState: noop };
Object.defineProperty(globalThis, 'navigator', { value: { userAgent: 'smoke' }, configurable: true });
globalThis.localStorage = {
    getItem: (k) => local.get(k) ?? null,
    setItem: (k, v) => { local.set(k, String(v)); onSet?.(k); },
    removeItem: (k) => { local.delete(k); },
    get length() { return local.size; },
    key: (i) => [...local.keys()][i] ?? null,
};
globalThis.self = globalThis;
globalThis.addEventListener = (type, fn) => { if (type === 'storage') onStorage = fn; };
globalThis.window = { addEventListener: noop, matchMedia: () => ({ matches: false }) };
globalThis.matchMedia = globalThis.window.matchMedia;
globalThis.document = { addEventListener: noop, querySelector: () => null, visibilityState: 'visible', location: globalThis.location };
const sent = [];
globalThis.fetch = async (_url, { body }) => { sent.push(...JSON.parse(body)); };

const analytics = await import('../js/analytics.js');
const names = () => sent.splice(0).map(e => e.name);

test('после отказа уходит только сам отказ, даже если событие пришло, пока он записывался', async (t) => {
    await analytics.initAnalytics();
    await analytics.flush();
    names();
    t.after(() => analytics.setShareAnalytics(false));   // снимает таймер отправки

    analytics.event('nav_search_abandoned', null, { navQuery: 'до отказа' });
    let during = 0;
    onSet = () => { during++; analytics.event('nav_search_abandoned', null, { navQuery: 'во время записи' }); analytics.flush(); };
    const off = analytics.setShareAnalytics(false);
    analytics.event('nav_search_abandoned', null, { navQuery: 'после отказа' });
    await analytics.flush();
    await off;
    onSet = null;
    assert.ok(during > 0, 'событие пришло, пока отказ записывался');
    assert.deepEqual(names(), ['share_analytics_changed']);
    assert.equal(analytics.isShareAnalyticsEnabled(), false);

    // Включили и сразу передумали: очередь переключений не включает сбор обратно.
    analytics.setShareAnalytics(true);
    await analytics.setShareAnalytics(false);
    assert.equal(analytics.isShareAnalyticsEnabled(), false);
    names();

    await analytics.setShareAnalytics(true);
    names();
    analytics.event('nav_search_abandoned', null, { navQuery: 'а'.repeat(301), count: 0 });
    analytics.event('nav_search_abandoned', null, { navQuery: 'тир', count: 1 });
    await analytics.flush();
    assert.deepEqual(sent.splice(0).map(e => e.extra), [{ count: 0 }, { navQuery: 'тир', count: 1 }]);
});

test('отказ в другой вкладке останавливает сбор и здесь', async (t) => {
    t.after(() => analytics.setShareAnalytics(false));
    await analytics.setShareAnalytics(true);
    names();
    const [key] = [...local.keys()].filter(k => /opt/i.test(k) && k.endsWith('.0'));
    analytics.event('nav_search_abandoned', null, { navQuery: 'тир' });
    local.set(key, 'true');
    await onStorage({ key });
    analytics.event('nav_search_abandoned', null, { navQuery: 'тир' });
    await analytics.flush();
    assert.deepEqual(names(), []);
    assert.equal(analytics.isShareAnalyticsEnabled(), false);
});
