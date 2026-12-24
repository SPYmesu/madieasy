// node --experimental-detect-module --test webapp/tests/
// Контракт — shared/.../data/model/WeekCalendar.kt: календарь МАДИ главнее
// чередования, чередование считается по понедельникам от текущей недели.
import { test } from 'node:test';
import assert from 'node:assert/strict';
// dateutil.js тянет platform.js, который при загрузке читает window и location.
// Каждый тестовый файл идёт в своём процессе, так что заглушки никому не мешают.
globalThis.window = {};
globalThis.location = { search: '' };
const { weekTypeForDate, fallbackWeekType, cachedWeekType } = await import('../js/dateutil.js');

const N = 'NUMERATOR';
const D = 'DENOMINATOR';
// Месяц здесь 1..12, как в дате; Date принимает 0..11.
const d = (y, m, day) => new Date(y, m - 1, day);
const entry = (startDay, startMonth, endDay, endMonth, type) => ({ startDay, startMonth, endDay, endMonth, type });

// 2025-10-13 — понедельник.
const today = d(2025, 10, 15);

test('точное попадание в запись календаря главнее чередования', () => {
    const cal = [entry(13, 10, 19, 10, D)];
    // По чередованию текущая неделя — числитель, календарь говорит иначе.
    assert.equal(weekTypeForDate(today, d(2025, 10, 16), N, cal), D);
    assert.equal(weekTypeForDate(today, d(2025, 10, 13), N, cal), D);
    assert.equal(weekTypeForDate(today, d(2025, 10, 19), N, cal), D);
});

test('дата вне записей календаря — чередование', () => {
    const cal = [entry(13, 10, 19, 10, D)];
    assert.equal(weekTypeForDate(today, d(2025, 10, 20), N, cal), D); // +1 неделя
    assert.equal(weekTypeForDate(today, d(2025, 10, 27), N, cal), N); // +2 недели
});

test('запись на стыке месяцев «29.12 - 03.01»', () => {
    const cal = [entry(29, 12, 3, 1, D)];
    assert.equal(weekTypeForDate(today, d(2025, 12, 29), N, cal), D);
    assert.equal(weekTypeForDate(today, d(2025, 12, 31), N, cal), D);
    assert.equal(weekTypeForDate(today, d(2026, 1, 1), N, cal), D);
    assert.equal(weekTypeForDate(today, d(2026, 1, 3), N, cal), D);
    // 28.12 и 04.01 за пределами записи: идут по чередованию.
    // 28.12.2025 (вс) — неделя от 22.12, это +10 недель от 13.10 — чётно, числитель.
    assert.equal(weekTypeForDate(today, d(2025, 12, 28), N, cal), N);
    // 04.01.2026 (вс) — неделя от 29.12, +11 недель — знаменатель.
    assert.equal(weekTypeForDate(today, d(2026, 1, 4), N, cal), D);
});

test('чередование через границу года', () => {
    // 2025-12-29 (пн) — +11 недель от 13.10; 2026-01-05 — +12.
    assert.equal(weekTypeForDate(today, d(2025, 12, 29), N, []), D);
    assert.equal(weekTypeForDate(today, d(2026, 1, 5), N, []), N);
    assert.equal(weekTypeForDate(today, d(2026, 1, 12), N, []), D);
    // Те же даты от знаменателя — наоборот.
    assert.equal(weekTypeForDate(today, d(2026, 1, 5), D, []), D);
});

test('воскресенье относится к неделе, начавшейся в понедельник до него', () => {
    // 19.10 (вс) — той же недели, что и 13.10; 20.10 (пн) — следующей.
    assert.equal(weekTypeForDate(today, d(2025, 10, 19), N, []), N);
    assert.equal(weekTypeForDate(today, d(2025, 10, 20), N, []), D);
    // Если «сегодня» — воскресенье, его неделя всё равно та, что началась 13.10.
    assert.equal(weekTypeForDate(d(2025, 10, 19), d(2025, 10, 13), N, []), N);
    assert.equal(weekTypeForDate(d(2025, 10, 19), d(2025, 10, 20), N, []), D);
});

test('прошедшая дата: отрицательная разница недель', () => {
    assert.equal(weekTypeForDate(today, d(2025, 10, 6), N, []), D);  // -1
    assert.equal(weekTypeForDate(today, d(2025, 10, 9), N, []), D);  // -1, четверг
    assert.equal(weekTypeForDate(today, d(2025, 9, 29), N, []), N);  // -2
    assert.equal(weekTypeForDate(today, d(2025, 9, 22), D, []), N);  // -3 от знаменателя
});

test('UNKNOWN без календаря остаётся UNKNOWN, календарь его перекрывает', () => {
    assert.equal(weekTypeForDate(today, d(2025, 10, 22), 'UNKNOWN', []), 'UNKNOWN');
    assert.equal(weekTypeForDate(today, d(2025, 10, 22), 'UNKNOWN'), 'UNKNOWN');
    assert.equal(weekTypeForDate(today, d(2025, 10, 16), 'UNKNOWN', [entry(13, 10, 19, 10, N)]), N);
});

test('fallbackWeekType: неделя с 1 сентября — числитель, дальше по чётности', () => {
    // 01.09.2025 — понедельник.
    assert.equal(fallbackWeekType(d(2025, 9, 1)), N);
    assert.equal(fallbackWeekType(d(2025, 9, 7)), N);
    assert.equal(fallbackWeekType(d(2025, 9, 8)), D);
    // Январь относится к учебному году, начатому прошлой осенью.
    // 05.01.2026: от недели 01.09.2025 прошло 18 недель.
    assert.equal(fallbackWeekType(d(2026, 1, 5)), N);
    assert.equal(fallbackWeekType(d(2026, 1, 12)), D);
});

test('тип из кэша относится к неделе записи: через неделю он другой', () => {
    const cached = { weekType: N, cachedAt: Date.UTC(2025, 9, 15, 9), weekCalendar: [] };
    assert.equal(cachedWeekType(cached, today), N);
    assert.equal(cachedWeekType(cached, d(2025, 10, 20)), D);
    assert.equal(cachedWeekType({ ...cached, weekType: undefined }, today), 'UNKNOWN');
});
