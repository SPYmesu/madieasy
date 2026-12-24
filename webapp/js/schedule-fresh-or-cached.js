// Что показать после ответа МАДИ. Зеркало ScheduleRepository.refreshSchedule:
// пустой ответ при 200 — заглушка техработ или пустая таблица, а не «пар нет»,
// поэтому непустой кэш этой же группы остаётся на экране с пометкой «устарело».
export function freshOrCachedSchedule(fresh, cachedEntry) {
    const usable = (cachedEntry?.schedule?.days || []).length > 0;
    if (usable && !(fresh?.days || []).length) {
        return { schedule: cachedEntry.schedule, stale: { since: cachedEntry.cachedAt || Date.now(), offline: false } };
    }
    return { schedule: fresh, stale: null };
}

/**
 * Оставить известные экзамены вместо ответа «нет данных»: он приходит и на заглушку техработ, и когда
 * группы нет в справочнике. Верим ему, когда впереди (с `today`, ГГГГ-ММ-ДД) нет ни экзаменов, ни дня их публикации.
 * Зеркало ScheduleRepository.refreshExamSchedule.
 */
export function keepsKnownExams(known, answer, today) {
    return (answer?.type || '').endsWith('NoData')
        && [known?.availableFrom || '', ...(known?.exams || []).map(e => e.dateTime.slice(0, 10))].some(d => d >= today);
}
