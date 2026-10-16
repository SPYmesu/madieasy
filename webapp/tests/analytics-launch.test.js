// node --experimental-detect-module --test webapp/tests/
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { launchAnalytics } from '../js/analytics-launch.js';

const APP = '0f8fad5b-d9cb-469f-a165-70867728950e';
const WEB = 'web-' + APP;
const app = { native: true, standalone: false };
const icon = { native: false, standalone: true };
const tab = { native: false, standalone: false };

test('WebView приложения берёт id и отказ приложения, адрес не трогает', () => {
    assert.deepEqual(launchAnalytics(`?native=1&aid=${APP}&lang=ru`, app), { id: APP, optOut: false, search: null });
    assert.deepEqual(launchAnalytics('?native=1&analytics=0', app), { id: null, optOut: true, search: null });
});

test('иконка берёт id из Safari и убирает параметры из адреса', () => {
    assert.deepEqual(launchAnalytics(`?aid=${WEB}`, icon), { id: WEB, optOut: false, search: '' });
    assert.deepEqual(launchAnalytics('?analytics=0&ref=qr', icon), { id: null, optOut: true, search: '?ref=qr' });
});

test('в обычной вкладке параметры не принимаются, но из адреса убираются', () => {
    assert.deepEqual(launchAnalytics(`?aid=${WEB}&analytics=0&from=a`, tab), { id: null, optOut: false, search: '?from=a' });
    assert.equal(launchAnalytics('?from=a&to=b', tab).search, null);
});

test('чужой формат id не принимается', () => {
    assert.equal(launchAnalytics(`?aid=${WEB}`, app).id, null, 'в WebView — только id приложения');
    assert.equal(launchAnalytics(`?aid=${APP}`, icon).id, null, 'у иконки — только id из Safari');
    assert.equal(launchAnalytics(`?aid=${WEB}x`, icon).id, null);
    assert.equal(launchAnalytics(`?aid=${APP.toUpperCase()}`, app).id, null);
});
