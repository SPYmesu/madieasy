// node --experimental-detect-module --test webapp/tests/
import { test } from 'node:test';
import assert from 'node:assert/strict';

const local = new Map();
globalThis.location = { search: '' };
globalThis.window = {};
globalThis.localStorage = {
    getItem: k => local.get(k) ?? null, setItem: (k, v) => { local.set(k, String(v)); }, removeItem: k => { local.delete(k); },
};
const { parseGroupName } = await import('../js/year-transition.js');
const { store, CACHE_KEYS } = await import('../js/cache.js');
const { tryAutoSetupCalendar, tryAutoSetupCurriculum } = await import('../js/auto-setup.js');

const NAME = '1бАС1';
const { specialtyCode, course } = parseGroupName(NAME);
const specialty = `Ст. 3++ - ${specialtyCode} - Z9_TEST_NONEXISTENT`;

test('группу сменили, пока искали её график и план, – прежняя не пишет их поверх новой', async () => {
    let chosen = NAME;
    globalThis.fetch = async url => {
        const selectors = String(url).includes('selectors');
        const curriculum = String(url).includes('curriculum');
        const body = selectors ? {
            years: [{ id: 1, displayName: '2026' }], forms: [{ id: 1 }], specialties: [{ id: 1, displayName: specialty }],
            courses: curriculum ? [{ id: 1, course, isAutumn: true, displayName: '1' }] : [course],
        } : {};
        if (!selectors && switched) chosen = 'Z9_OTHER';
        return { ok: true, status: 200, text: async () => JSON.stringify(body) };
    };
    let switched;
    for (switched of [true, false]) {
        for (const [key, setup] of [[CACHE_KEYS.calendar, tryAutoSetupCalendar], [CACHE_KEYS.curriculum, tryAutoSetupCurriculum]]) {
            local.clear();
            chosen = NAME;
            assert.equal(await setup(NAME, () => chosen === NAME), !switched, key);
            assert.equal(!!await store.getJson(key), !switched, key);
        }
    }
});
