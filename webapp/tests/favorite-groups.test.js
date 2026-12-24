// node --experimental-detect-module --test webapp/tests/
import { test } from 'node:test';
import assert from 'node:assert/strict';

globalThis.location = { search: '' };
const local = new Map();
globalThis.localStorage = {
    getItem: k => local.get(k) ?? null, setItem: (k, v) => { local.set(k, String(v)); }, removeItem: k => { local.delete(k); },
};
globalThis.window = {};
const { loadFavoriteGroups, toggleFavoriteGroup } = await import('../js/group-list.js');
const { startDayPosition } = await import('../js/dateutil.js');

test('звёздочка добавляет и убирает только свою группу', async () => {
    const shown = await loadFavoriteGroups();
    await toggleFavoriteGroup(shown, '1бИС1');
    await toggleFavoriteGroup(shown, '2бИС1');
    await toggleFavoriteGroup(shown, '1бИС1');
    assert.deepEqual([...shown], ['2бИС1']);
    assert.deepEqual([...await loadFavoriteGroups()], ['2бИС1']);
});

test('вкладка с устаревшим списком не стирает избранное другой вкладки', async () => {
    const stale = await loadFavoriteGroups();
    await toggleFavoriteGroup(await loadFavoriteGroups(), '3бИС1');
    await toggleFavoriteGroup(stale, '4бИС1');
    const saved = await loadFavoriteGroups();
    assert.ok(saved.has('3бИС1') && saved.has('4бИС1'));
});

test('неделя открывается на сегодня или ближайшем следующем дне с парами', () => {
    assert.equal(startDayPosition([0, 2, 4], 2), 1);
    assert.equal(startDayPosition([0, 2, 4], 3), 2);
    assert.equal(startDayPosition([0, 2, 4], 6), 0);
    assert.equal(startDayPosition([], 1), 0);
});
