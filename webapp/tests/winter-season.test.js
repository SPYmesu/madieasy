// node --experimental-detect-module --test webapp/tests/
// Границы сезона зимнего оформления: getMonth() в JS с нуля, легко промахнуться на месяц.
import { test } from 'node:test';
import assert from 'node:assert/strict';
const { isWinterSeason, winterEnabled, longShape } = await import('../js/winter.js');

const d = (m, day) => new Date(2026, m - 1, day);

test('сезон с 25 ноября по 1 марта включительно', () => {
    assert.equal(isWinterSeason(d(11, 24)), false);
    assert.equal(isWinterSeason(d(11, 25)), true);
    assert.equal(isWinterSeason(d(12, 31)), true);
    assert.equal(isWinterSeason(d(2, 28)), true);
    assert.equal(isWinterSeason(d(3, 1)), true);
    assert.equal(isWinterSeason(d(3, 2)), false);
    assert.equal(isWinterSeason(d(7, 1)), false);
});

test('настройка по умолчанию включена, выключается явно', () => {
    assert.equal(winterEnabled({}, d(12, 1)), true);
    assert.equal(winterEnabled({ winterDecor: false }, d(12, 1)), false);
    assert.equal(winterEnabled({ winterDecor: true }, d(6, 1)), false);
});

test('снег на нижнем меню и карточках пар лежит буграми, а не ровно', () => {
    for (let run = 0; run < 200; run++) {
        const shape = longShape(180);
        const peaks = shape.filter((h, i) => i > 0 && i < 179 && h > shape[i - 1] && h >= shape[i + 1]).length;
        assert.ok(peaks >= 3, `бугров: ${peaks}`);
        assert.ok(Math.max(...shape) - Math.min(...shape) > 0.3);
        assert.ok(shape.every(h => h > 0 && h <= 1));
    }
});
