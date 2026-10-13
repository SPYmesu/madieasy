// node --experimental-detect-module --test webapp/tests/
// Контракт — AcademicCalendar.currentPeriod в shared/.../data/model/AcademicCalendar.kt.
import { test } from 'node:test';
import assert from 'node:assert/strict';
// dateutil.js тянет platform.js, который при загрузке читает window и location.
globalThis.window = {};
globalThis.location = { search: '' };
const { currentPeriod } = await import('../js/dateutil.js');

const act = (start, end, type) => ({ start, end, type, rawTitle: '' });
const meta = { semester1Start: '2026-09-01', semester2Start: '2027-02-01' };
// МАДИ отдаёт 2бАСУ без строк осеннего семестра: его начало только в шапке.
const noAutumn = {
    meta,
    holidays: [],
    semesters: [{
        number: 2,
        activities: [
            act('2027-02-01', null, 'SEMESTER_START'),
            act('2027-02-01', '2027-06-03', 'THEORY'),
        ],
    }],
};

test('до семестра без интервалов следующий период — его начало из шапки', () => {
    const p = currentPeriod(noAutumn, new Date(2026, 7, 26));
    assert.deepEqual([p.activity.type, p.activity.start, p.isNow], ['THEORY', '2026-09-01', false]);
});

test('посреди семестра без интервалов периода нет', () => {
    assert.equal(currentPeriod(noAutumn, new Date(2026, 9, 12)), null);
});
