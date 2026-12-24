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

test('несохранённая звёздочка возвращается, но не перебивает более новое нажатие', async () => {
    // Ровно то, что нужно карточке от DOM.
    class Node { constructor() { this.attrs = {}; this.on = {}; this.classList = { toggle() {} }; } setAttribute(k, v) { this.attrs[k] = v; }
        addEventListener(k, f) { this.on[k] = f; } appendChild(n) { (this.kids ??= []).push(n); } replaceChildren() {} }
    globalThis.Node = Node;
    globalThis.document = { createElement: () => new Node(), createElementNS: () => new Node(), createTextNode: () => new Node() };
    const { groupCards } = await import('../js/group-list.js');
    const favorites = new Set();
    const [row] = groupCards({ groups: [{ name: '5бИС1' }], favorites, searching: false, onSelect() {} });
    const star = row.kids[1];
    const save = localStorage.setItem;
    const full = () => { throw new Error('QuotaExceededError'); };

    localStorage.setItem = full;
    await star.on.click();
    assert.equal(star.attrs['aria-pressed'], 'false');

    // Пока звезда сохранялась, поиск построил карточку заново – вернуться должна видимая звезда.
    const rolledBack = star.on.click();
    const [rebuilt] = groupCards({ groups: [{ name: '5бИС1' }], favorites, searching: true, onSelect() {} });
    assert.equal(rebuilt.kids[1].attrs['aria-pressed'], 'true');
    await rolledBack;
    assert.equal(rebuilt.kids[1].attrs['aria-pressed'], 'false');

    const failed = star.on.click();
    // Неудачная запись уже перечитывает список – в этот момент нажимают ещё дважды, и место нашлось.
    const read = localStorage.getItem;
    let again;
    let fails = 0;
    localStorage.setItem = () => { fails++; full(); };
    localStorage.getItem = k => {
        if (fails && !again) { localStorage.setItem = save; localStorage.getItem = read; star.on.click(); again = star.on.click(); }
        return read(k);
    };
    await failed; await again;
    localStorage.getItem = read; localStorage.setItem = save;
    assert.equal(star.attrs['aria-pressed'], 'true');
    assert.ok((await loadFavoriteGroups()).has('5бИС1'));
});
