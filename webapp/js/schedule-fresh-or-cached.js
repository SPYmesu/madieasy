// Что показать после ответа МАДИ. Зеркало ScheduleRepository.refreshSchedule:
// пустой ответ при 200 — заглушка техработ или пустая таблица, а не «пар нет»,
// поэтому непустой кэш этой же группы остаётся на экране с пометкой «устарело».
export function freshOrCachedSchedule(fresh, cachedEntry, groupId) {
    const usable = !!cachedEntry
        && cachedEntry.groupId === groupId
        && (cachedEntry.schedule?.days || []).length > 0;
    if (usable && !(fresh?.days || []).length) {
        return { schedule: cachedEntry.schedule, stale: { since: cachedEntry.cachedAt || Date.now(), offline: false } };
    }
    return { schedule: fresh, stale: null };
}
