/**
 * Переклички старосты: беседы, которыми он управляет, и история по парам.
 * Работает только внутри соцсети с нашим ботом (пока Telegram): кто открыл,
 * сервер узнаёт из подписи `socialAuth()`. У остальных список бесед пуст,
 * и ни пункта в меню, ни кнопок у пар нет. В мобильном приложении раздела нет.
 */
import { api } from './api.js';
import { atom } from './state.js';
import { socialAuth } from './platform.js';
import { isoDate, isSameDate, parseTimeRange } from './dateutil.js';

/** Беседы под управлением человека; пусто – раздел скрыт. */
export const rollcallChats = atom([]);
/** id беседы → её переклички, новые сверху. */
export const rollcallHistory = atom({});

export const rollcallAvailable = () => !!socialAuth();

const call = (path, opts) => api.rollcall(path, socialAuth(), opts);

/** Методы сервера (`rollcall/RollcallRoutes.kt`). */
export const rollcallApi = {
    chats:         ()                  => call('/chats'),
    saveSettings:  (chat, patch)       => call(`/chats/${chat}`, { method: 'PATCH', body: patch }),
    students:      (chat)              => call(`/chats/${chat}/students`),
    saveStudent:   (chat, user, patch) => call(`/chats/${chat}/students/${user}`, { method: 'PATCH', body: patch }),
    deleteStudent: (chat, user)        => call(`/chats/${chat}/students/${user}`, { method: 'DELETE' }),
    history:       (chat)              => call(`/chats/${chat}/rollcalls`),
    get:           (chat, id)          => call(`/chats/${chat}/rollcalls/${id}`),
    start:         (chat, lesson)      => call(`/chats/${chat}/rollcalls`, { method: 'POST', body: lesson }),
    finish:        (chat, id)          => call(`/chats/${chat}/rollcalls/${id}/finish`, { method: 'POST' }),
};

/** Обновляет список бесед. Ошибка сети прежний список не прячет. */
export async function loadRollcallChats() {
    if (!rollcallAvailable()) return [];
    const chats = await rollcallApi.chats();
    rollcallChats.set(chats);
    return chats;
}

/** Загрузка при старте: разовый сбой не должен прятать раздел на весь сеанс. */
export async function bootRollcallChats(load = loadRollcallChats, delays = [5000, 30000]) {
    for (const delay of [0, ...delays]) {
        if (delay) await new Promise(resolve => setTimeout(resolve, delay));
        try { return await load(); } catch { /* следующая попытка */ }
    }
    return [];
}

export function putRollcallChat(chat) {
    rollcallChats.update(list => list.map(c => (c.id === chat.id ? chat : c)));
}

export async function loadRollcallHistory(chatId) {
    const list = await rollcallApi.history(chatId);
    rollcallHistory.update(all => ({ ...all, [chatId]: list }));
    return list;
}

/** Беседа группы, чьё расписание на экране; у преподавателя её не бывает. */
export function chatOfSubject(chats, subject) {
    if (!subject || subject.kind === 'teacher') return null;
    const name = subject.linkName || subject.name;
    return chats.find(c => c.settings.group?.name === name) || null;
}

/**
 * Что показать у пары: `{ rollcall }` – уже проведённая или идущая перекличка,
 * `{ start: true }` – можно провести, `null` – пара ещё не началась.
 */
export function lessonRollcall(history, lesson, date, today, minutesNow) {
    const day = isoDate(date);
    const rollcall = (history || []).find(r => r.lesson
        && r.lesson.date === day && r.lesson.time === lesson.time && r.lesson.subject === lesson.subject);
    if (rollcall) return { rollcall };
    // У заочных экзаменов только начало («16:00») – диапазона нет. Времени нет совсем –
    // сервер такую пару не примет, кнопка только обманула бы.
    const start = parseTimeRange(lesson.time)?.start ?? startMinute(lesson.time);
    if (start == null) return null;
    if (!isSameDate(date, today)) return date < today ? { start: true } : null;
    return minutesNow >= start ? { start: true } : null;
}

function startMinute(time) {
    const m = /^\s*(\d{1,2}):(\d{2})/.exec(time || '');
    return m ? +m[1] * 60 + +m[2] : null;
}

/** Есть ли незавершённая перекличка: её счётчики на экране ещё меняются. */
export const hasActiveRollcall = (history) => (history || []).some(r => !r.finishedAt);
