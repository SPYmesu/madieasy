// node --experimental-detect-module --test webapp/tests/
import { test } from 'node:test';
import assert from 'node:assert/strict';

// Облако Telegram, где записи первого значения (буквы «а», три куска)
// доходят дольше записей второго — ответы приходят не в том порядке, в
// каком ушли запросы.
const cloudData = new Map();
const slow = (v) => typeof v === 'string' && (v.includes('а') || v === '3');
const later = (fn, v) => setTimeout(fn, slow(v) ? 20 : 1);
globalThis.location = { search: '' };
globalThis.localStorage = { getItem: () => null, setItem() {}, removeItem() {} };
globalThis.window = {
    Telegram: {
        WebApp: {
            initData: 'query_id=Z9_TEST_NONEXISTENT',
            CloudStorage: {
                getItem: (k, cb) => later(() => cb(null, cloudData.get(k) ?? '')),
                setItem: (k, v, cb) => later(() => { cloudData.set(k, v); cb(null, true); }, v),
                removeItem: (k, cb) => later(() => { cloudData.delete(k); cb(null, true); }),
            },
        },
    },
};
const { store } = await import('../js/cache.js');

test('две записи одного ключа без await не перемешивают куски', async () => {
    await store.setJson('k', { notes: 'в'.repeat(20000) });
    const first = { notes: 'а'.repeat(9000) };
    const second = { notes: 'б'.repeat(4000) };

    await Promise.all([store.setJson('k', first), store.setJson('k', second)]);

    assert.deepEqual(await store.getJson('k'), second);
});
