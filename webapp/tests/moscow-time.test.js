// node --experimental-detect-module --test webapp/tests/
// Расписание МАДИ московское: «сегодня» и текущая минута берутся по Москве,
// а не по поясу устройства. Тест идёт в своём процессе — подмена пояса и
// часов никому не мешает.
import { test, mock } from 'node:test';
import assert from 'node:assert/strict';

process.env.TZ = 'Asia/Vladivostok'; // UTC+10, Москва — UTC+3
globalThis.window = {};
globalThis.location = { search: '' };
const { todayLocal, currentMinutes, madiNow } = await import('../js/dateutil.js');

test('во Владивостоке уже среда, в Москве ещё вторник 18:30', () => {
    // 15:30 UTC: Владивосток 01:30 среды, Москва 18:30 вторника.
    mock.timers.enable({ apis: ['Date'], now: Date.UTC(2026, 9, 20, 15, 30) });
    try {
        const today = todayLocal();
        assert.equal(today.getDate(), 20);
        assert.equal(today.getDay(), 2);
        assert.equal(currentMinutes(), 18 * 60 + 30);
        // Время экзамена без пояса читается как московское: экзамен в 19:00 ещё впереди.
        assert.ok(new Date('2026-10-20T19:00') > madiNow());
    } finally {
        mock.timers.reset();
    }
});

test('madiNow(момент) переводит произвольный момент в московскую дату', () => {
    // Запись кэша в 15:30 UTC: у владивостокца уже среда, по Москве ещё вторник.
    const d = madiNow(new Date(Date.UTC(2026, 9, 20, 15, 30)));
    assert.equal(d.getDate(), 20);
    assert.equal(d.getHours(), 18);
});
