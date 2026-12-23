/**
 * Уведомления о парах от бота — webapp-сторона мобильных
 * NotificationSettings. В Telegram мини-приложение в фоне ничего не умеет,
 * поэтому присылает их бот, а настройки хранит сервер (экземпляр с ботом).
 * Пары считаются по очной группе: её и учебный график сервер получает отсюда.
 */
import { api } from './api.js';
import { appState } from './main.js';
import { telegramInitData } from './platform.js';
import { store, CACHE_KEYS } from './cache.js';

export const DEFAULT_NOTIFICATION_SETTINGS = {
    firstLessonEnabled: false, firstLessonMinutes: 30,
    afterGapEnabled: false, afterGapMinutes: 10,
};

/** Уведомления доступны: открыто в Telegram и выбрана очная группа. */
export function notificationsAvailable() {
    return !!telegramInitData() && !!appState.selectedGroup.get();
}

/** Текущие настройки с сервера; не включены — значения по умолчанию. */
export async function loadNotificationSettings() {
    try {
        return (await api.notifications.get(telegramInitData())).settings;
    } catch (e) {
        if (e.status === 404) return { ...DEFAULT_NOTIFICATION_SETTINGS };
        throw e;
    }
}

/** Сохраняет настройки для выбранной группы; оба выключателя выключены — сервер всё удаляет. */
export async function saveNotificationSettings(settings) {
    const group = appState.selectedGroup.get();
    if (!group) return;
    const cached = await store.getJson(CACHE_KEYS.calendar, null).catch(() => null);
    await api.notifications.put(telegramInitData(), {
        settings,
        group: { id: group.id, name: group.linkName || group.name },
        calendar: cached?.selection || null,
    });
}

/**
 * При запуске и смене группы переносит включённые уведомления на текущую
 * группу и её учебный график — иначе бот слал бы пары прежней группы.
 */
export function startNotificationSync() {
    if (!telegramInitData()) return;
    appState.selectedGroup.subscribe(async (group) => {
        if (!group) return;
        try {
            const current = await api.notifications.get(telegramInitData());
            await saveNotificationSettings(current.settings);
        } catch { /* не включены или сервер недоступен – синхронизировать нечего */ }
    });
}
