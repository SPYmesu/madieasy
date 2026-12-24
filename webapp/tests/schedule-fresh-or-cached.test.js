// node --experimental-detect-module --test webapp/tests/
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { freshOrCachedSchedule, keepsKnownExams } from '../js/schedule-fresh-or-cached.js';

const full = { days: [{ dayOfWeek: 'Понедельник', lessons: [], allDay: [{ title: 'СРС', frequency: 'WEEKLY' }] }] };
const empty = { days: [] };
const cached = (schedule = full) => ({ schedule, cachedAt: 123 });

test('пустой ответ МАДИ не затирает кэш: кэш остаётся и помечен устаревшим', () => {
    const r = freshOrCachedSchedule(empty, cached());
    assert.equal(r.schedule, full);
    assert.deepEqual(r.stale, { since: 123, offline: false });
});

test('непустой ответ заменяет кэш, пометки нет', () => {
    const fresh = { days: [{ dayOfWeek: 'Вторник', lessons: [], allDay: [] }] };
    const r = freshOrCachedSchedule(fresh, cached());
    assert.equal(r.schedule, fresh);
    assert.equal(r.stale, null);
});

test('без кэша пустой ответ показывается как есть', () => {
    const r = freshOrCachedSchedule(empty, null);
    assert.equal(r.schedule, empty);
    assert.equal(r.stale, null);
});

test('пустой кэш не в счёт', () => {
    assert.equal(freshOrCachedSchedule(empty, cached(empty)).stale, null);
});

test('кэш узнаёт группу по имени, а запись прежней версии – по id', async () => {
    globalThis.location = { search: '' };
    const local = new Map();
    globalThis.localStorage = {
        getItem: k => local.get(k) ?? null, setItem: (k, v) => { local.set(k, String(v)); }, removeItem: k => { local.delete(k); },
    };
    globalThis.window = {};
    const { store, cachedScheduleOf, CACHE_KEYS } = await import('../js/cache.js');
    const hit = async (entry, group) => { await store.setJson(CACHE_KEYS.schedule, entry); return !!await cachedScheduleOf(group); };
    assert.equal(await hit({ groupId: 1, groupName: 'A' }, { id: 9, name: 'A' }), true);
    assert.equal(await hit({ groupId: 1, groupName: 'A' }, { id: 1, name: 'B' }), false);
    assert.equal(await hit({ groupId: 1 }, { id: 1, name: 'A' }), true);
    assert.equal(await hit({ groupId: 1 }, { id: 9, name: 'A' }), false);
});

test('«нет данных» не прячет предстоящие экзамены, а прошедшую сессию убирает', () => {
    const known = { type: 'Ready', exams: [{ dateTime: '2026-01-10T09:00' }, { dateTime: '2026-01-15T09:00' }] };
    const noData = { type: 'su.spyme.madieasy.data.model.ExamScheduleState.NoData' };
    assert.equal(keepsKnownExams(known, noData, '2026-01-15'), true);
    assert.equal(keepsKnownExams(known, noData, '2026-01-16'), false);
    assert.equal(keepsKnownExams(known, { type: 'Ready', exams: [] }, '2026-01-01'), false);
    assert.equal(keepsKnownExams(null, noData, '2026-01-01'), false);
    const notYet = { type: 'NotYet', availableFrom: '2026-01-10' };
    assert.equal(keepsKnownExams(notYet, noData, '2026-01-10'), true);
    assert.equal(keepsKnownExams(notYet, noData, '2026-01-11'), false);
});
