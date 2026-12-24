// node --experimental-detect-module --test webapp/tests/
// Контракт — IcsExporter.exportEnd: без учебного графика выгрузка идёт до конца
// календарного полугодия и не кончается раньше сегодняшнего дня.
import { test } from 'node:test';
import assert from 'node:assert/strict';
globalThis.window = {};
globalThis.location = { search: '' };
const { exportEnd, isoDate } = await import('../js/dateutil.js');

const end = (y, m, day) => isoDate(exportEnd(new Date(y, m - 1, day), null));

test('без графика: весна до 30 июня, осень до 31 декабря', () => {
    assert.equal(end(2027, 2, 10), '2027-06-30');
    assert.equal(end(2027, 6, 15), '2027-06-30');
    assert.equal(end(2026, 7, 1), '2026-12-31');
});

test('по графику — конец ближайшей незакончившейся теории', () => {
    const calendar = { semesters: [{ activities: [
        { type: 'THEORY', start: '2026-09-01', end: '2026-12-27' },
        { type: 'THEORY', start: '2027-02-08', end: '2027-05-30' },
    ] }] };
    assert.equal(isoDate(exportEnd(new Date(2026, 9, 14), calendar)), '2026-12-27');
    assert.equal(isoDate(exportEnd(new Date(2027, 0, 10), calendar)), '2027-05-30');
});

test('семестр без интервалов кончается с полугодием и до начала следующего', () => {
    const calendar = {
        meta: { semester1Start: '2026-09-01', semester2Start: '2027-02-01' },
        semesters: [{ activities: [
            { type: 'SEMESTER_START', start: '2027-02-01', end: null },
            { type: 'THEORY', start: '2027-02-01', end: '2027-06-03' },
        ] }],
    };
    assert.equal(isoDate(exportEnd(new Date(2026, 9, 7), calendar)), '2026-12-31');
    assert.equal(isoDate(exportEnd(new Date(2027, 0, 10), calendar)), '2027-01-31');
    assert.equal(isoDate(exportEnd(new Date(2027, 2, 1), calendar)), '2027-06-03');
});
