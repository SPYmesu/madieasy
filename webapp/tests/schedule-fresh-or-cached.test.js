// node --experimental-detect-module --test webapp/tests/
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { freshOrCachedSchedule } from '../js/schedule-fresh-or-cached.js';

const full = { days: [{ dayOfWeek: 'Понедельник', lessons: [], allDay: [{ title: 'СРС', frequency: 'WEEKLY' }] }] };
const empty = { days: [] };
const cached = (groupId = 1, schedule = full) => ({ groupId, schedule, cachedAt: 123 });

test('пустой ответ МАДИ не затирает кэш: кэш остаётся и помечен устаревшим', () => {
    const r = freshOrCachedSchedule(empty, cached(), 1);
    assert.equal(r.schedule, full);
    assert.deepEqual(r.stale, { since: 123, offline: false });
});

test('непустой ответ заменяет кэш, пометки нет', () => {
    const fresh = { days: [{ dayOfWeek: 'Вторник', lessons: [], allDay: [] }] };
    const r = freshOrCachedSchedule(fresh, cached(), 1);
    assert.equal(r.schedule, fresh);
    assert.equal(r.stale, null);
});

test('без кэша пустой ответ показывается как есть', () => {
    const r = freshOrCachedSchedule(empty, null, 1);
    assert.equal(r.schedule, empty);
    assert.equal(r.stale, null);
});

test('кэш другой группы или пустой кэш не в счёт', () => {
    assert.equal(freshOrCachedSchedule(empty, cached(2), 1).schedule, empty);
    assert.equal(freshOrCachedSchedule(empty, cached(1, empty), 1).stale, null);
});
