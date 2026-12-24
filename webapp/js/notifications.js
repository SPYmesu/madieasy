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
import { AUTO_SETUP_GROUP_KEY } from './auto-setup.js';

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

/** Выбранная группа и её график. */
async function target(group) {
    const [cached, builtFor] = await Promise.all([CACHE_KEYS.calendar, AUTO_SETUP_GROUP_KEY]
        .map(key => store.getJson(key, null).catch(() => null)));
    return {
        group: { id: group.id, name: group.linkName || group.name },
        // Сразу после смены группы в кэше ещё график прежней: свой придёт с автонастройкой. Чей он,
        // записано в нём самом, а в сохранённом прежними версиями – только в метке автонастройки.
        calendar: ((cached?.group ?? builtFor) === group.name && cached?.selection) || null,
    };
}

/** Сохраняет настройки для выбранной группы; оба выключателя выключены — сервер всё удаляет. */
export async function saveNotificationSettings(settings) {
    const group = appState.selectedGroup.get();
    if (group) await api.notifications.put(telegramInitData(), { settings, ...await target(group) });
}

let syncing = Promise.resolve();

/** Переносит включённые уведомления на текущую группу и её учебный график. По очереди: последний вызов – последний и на сервере. */
export function syncNotifications() {
    if (!telegramInitData()) return;
    syncing = syncing.then(async () => {
        const group = appState.selectedGroup.get();
        if (!group) return;
        // Сервер недоступен – перенесёт следующий запуск.
        try { await api.notifications.patch(telegramInitData(), await target(group)); } catch { /* см. выше */ }
    });
}

/** При запуске и смене группы – иначе бот слал бы пары прежней. Второй раз зовёт автонастройка, когда готов график. */
export function startNotificationSync() {
    appState.selectedGroup.subscribe(() => syncNotifications());
}
