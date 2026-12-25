// node --experimental-detect-module --test webapp/tests/
import { test } from 'node:test';
import assert from 'node:assert/strict';

globalThis.location = { search: '' };
globalThis.window = { Telegram: { WebApp: { initData: 'query_id=Z9_TEST_NONEXISTENT', initDataUnsafe: { user: { id: 1 } } } } };
const platform = await import('../js/platform.js');
const { store } = await import('../js/cache.js');

test('Telegram без CloudStorage: настройка с другого устройства отсюда не видна', () => {
    assert.equal(platform.platformName, 'telegram');
    assert.equal(platform.hasCloud, false);
    assert.equal(store.cloudLost('app.analytics.optOut'), true);
});
