// node --experimental-detect-module --test webapp/tests/
import { test } from 'node:test';
import assert from 'node:assert/strict';

const local = new Map();
const noop = () => {};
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
globalThis.self = globalThis;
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
    const off = analytics.setShareAnalytics(false);
    analytics.event('nav_search_abandoned', null, { navQuery: 'после отказа' });
    await analytics.flush();
    await off;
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
