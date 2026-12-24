// node --experimental-detect-module --test webapp/tests/
import { test } from 'node:test';
import assert from 'node:assert/strict';

// Настоящий MAX Bridge на данных запуска из фрагмента адреса, как их передаёт клиент.
const launch = 'user=' + encodeURIComponent('{"id":42,"first_name":"Z9 & Z9"}') + '&start_param=d20261024-group-1234&auth_date=1&hash=0';
const session = new Map();
globalThis.location = {
    search: '', pathname: '/', hostname: 'madieasy.spyme.su', origin: 'https://madieasy.spyme.su', href: 'https://madieasy.spyme.su/',
    hash: '#WebAppData=' + encodeURIComponent(launch) + '&WebAppPlatform=android&WebAppVersion=1',
};
globalThis.sessionStorage = { getItem: k => session.get(k) ?? null, setItem: (k, v) => { session.set(k, v); } };
const sent = [];
globalThis.window = {
    addEventListener() {},
    WebViewHandler: { postEvent: (name, data) => { sent.push([name, JSON.parse(data || '{}')]); }, resolveShare() {} },
    // SDK Telegram загружен всегда, но вне Telegram без данных.
    Telegram: { WebApp: { initData: '' } },
};
await import('../assets/vendor/max-web-app.js');
const platform = await import('../js/platform.js');

test('запуск из MAX определяется по данным мостика', () => {
    assert.equal(platform.platformName, 'max');
    assert.equal(platform.userId(), 42);
    assert.equal(platform.anonIdPrefix(), 'max');
    assert.equal(platform.startupSource(), 'max-android');
    assert.equal(platform.startParam(), 'd20261024-group-1234');
    assert.equal(platform.startupRef(), null);
    assert.equal(platform.hasCloud, false);
    // Подпись уходит серверу как есть: он сверяет её с токеном бота.
    assert.deepEqual(platform.socialAuth(), { 'X-Max-Init-Data': launch });
});

test('мостик без данных запуска – обычный браузер', async () => {
    globalThis.window.WebApp = { initData: null };
    const web = await import('../js/platform.js?web');
    assert.equal(web.platformName, 'web');
});
