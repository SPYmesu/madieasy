/**
 * Хранилище пользовательских данных. По умолчанию используем облако
 * платформы (Telegram CloudStorage / VK Storage) — оно синхронизируется
 * между устройствами пользователя. Если облако недоступно (нет API) или
 * просто не отвечает, прозрачно фолбэчим в localStorage.
 *
 * Различия SDK спрятаны в platform.js — здесь только оркестрация:
 * «попробуй облако, при таймауте/ошибке уйди в localStorage и больше в
 * эту сессию облако не дёргай».
 *
 * Из реальных проблем: tdesktop 9.6 рапортует, что CloudStorage есть,
 * но callback'и `getItem`/`setItem` иногда вообще не вызываются — и
 * весь бутстрап висит. Поэтому каждый облачный вызов в platform.js
 * обёрнут в жёсткий таймаут. Если он истёк — падаем на localStorage и
 * помечаем (на сессию), что облако ненадёжно, чтобы не ждать на каждом
 * следующем вызове.
 *
 * `get`/`set` работают с сырыми строками один-к-одному. `getJson`/
 * `setJson` режут значение на куски: у Telegram CloudStorage потолок
 * около 4096 символов на ключ, а недельное расписание, график и десяток
 * заметок его перебирают. Отказ записи там не локальный — он выключает
 * облако на всю сессию для всех ключей, поэтому режем всё, что ходит
 * через JSON, а не отдельные «заведомо большие» ключи.
 */

import { hasCloud, cloud } from './platform.js';

/** Кэши, которые читают несколько экранов. */
export const CACHE_KEYS = {
    // Расписание группы вместе с сессией (examState). В облако мессенджера
    // пишется кусками (см. setJson): неделя пар не влезает в один ключ.
    schedule: 'app.cachedSchedule',
    calendar: 'app.cachedCalendar',
    curriculum: 'app.cachedCurriculum',
};

let cloudIsDead = false;        // ставим в true при первом таймауте и больше не снимаем

/** Кусок значения для setJson. С запасом под лимит Telegram (~4096 символов на ключ). */
const CHUNK_SIZE = 3500;

function cloudUsable() {
    return hasCloud && cloud != null && !cloudIsDead;
}

export const store = {
    async get(key) {
        if (cloudUsable()) {
            try {
                const value = await cloud.getItem(key);
                // Пусто в облаке — смотрим зеркало: в прошлой сессии облако могло
                // отвалиться, и запись (выбор группы, заметки) ушла только сюда.
                if (value != null && value !== '') return value;
            } catch (e) {
                markCloudDead(e);
            }
        }
        try { return localStorage.getItem(key); } catch { return null; }
    },

    async set(key, value) {
        if (cloudUsable()) {
            try {
                await cloud.setItem(key, value);
                try { localStorage.setItem(key, value); } catch {}
                return;
            } catch (e) {
                markCloudDead(e);
            }
        }
        try { localStorage.setItem(key, value); } catch {}
    },

    /** Убирает и сам ключ, и все его куски. */
    async remove(key) {
        const count = parseInt(await this.get(`${key}.n`), 10) || 0;
        for (let i = 0; i < count; i++) await removeRaw(`${key}.${i}`);
        if (count) await removeRaw(`${key}.n`);
        await removeRaw(key);
    },

    /**
     * Читает значение, записанное `setJson`: `key.n` — число кусков,
     * `key.0…key.N-1` — сами куски. Записи, сделанные до перехода на
     * нарезку, лежат одним куском под самим `key` — их тоже подхватываем.
     */
    async getJson(key, fallback = null) {
        const count = parseInt(await this.get(`${key}.n`), 10);
        if (!Number.isFinite(count) || count <= 0) {
            const raw = await this.get(key);
            if (!raw) return fallback;
            try { return JSON.parse(raw); } catch { return fallback; }
        }
        const parts = [];
        for (let i = 0; i < count; i++) {
            const part = await this.get(`${key}.${i}`);
            // Кусок потерялся (обрыв записи, чистка облака) — считаем, что
            // кэша нет: собирать значение из половины нельзя.
            if (part == null) return fallback;
            parts.push(part);
        }
        try { return JSON.parse(parts.join('')); } catch { return fallback; }
    },

    /**
     * Записи одного ключа идут строго по очереди: запись — это несколько
     * вызовов, и две параллельные (кэш расписания пишется без await) перемешали
     * бы куски — getJson вернул бы fallback, а для заметок это потеря данных.
     */
    async setJson(key, value) {
        const raw = JSON.stringify(value) ?? 'null';
        const previous = writeQueues.get(key) || Promise.resolve();
        const next = previous.catch(() => {}).then(() => writeChunks(this, key, raw));
        writeQueues.set(key, next);
        try { await next; } finally { if (writeQueues.get(key) === next) writeQueues.delete(key); }
    },

    /**
     * Считает занятость облачного хранилища: общее количество ключей и
     * суммарный размер в байтах. Best-effort — если что-то пошло не
     * так, возвращает `null`. Нужно, чтобы заранее предупредить
     * пользователя «вы упёрлись в лимит», пока запись и чтение не
     * начали тихо ломаться.
     */
    async cloudUsage() {
        if (!cloudUsable()) return null;
        let keys;
        try {
            keys = await cloud.getKeys();
        } catch { return null; }
        if (!keys.length) return { keys: 0, bytes: 0 };
        let items;
        try {
            items = await cloud.getItems(keys);
        } catch { return null; }
        let bytes = 0;
        for (const k of keys) bytes += (items[k] || '').length;
        return { keys: keys.length, bytes };
    },
};

/** Очередь записей setJson по ключу. */
const writeQueues = new Map();

async function writeChunks(s, key, raw) {
    const parts = [];
    for (let i = 0; i < raw.length; i += CHUNK_SIZE) parts.push(raw.slice(i, i + CHUNK_SIZE));
    const previous = parseInt(await s.get(`${key}.n`), 10) || 0;
    await s.set(`${key}.n`, String(parts.length));
    for (let i = 0; i < parts.length; i++) await s.set(`${key}.${i}`, parts[i]);
    // Хвост от прошлой, более длинной записи убираем — иначе он висит
    // в облаке и занимает ключи (у Telegram их не больше 1024).
    for (let i = parts.length; i < previous; i++) await removeRaw(`${key}.${i}`);
    // Первая нарезанная запись поверх старой цельной — старую убираем,
    // иначе она останется висеть и всплывёт, если куски потеряются.
    if (!previous) await removeRaw(key);
}

/** Удаление одного конкретного ключа, без разбора кусков. */
async function removeRaw(key) {
    if (cloudUsable()) {
        try { await cloud.removeItem(key); } catch (e) { markCloudDead(e); }
    }
    try { localStorage.removeItem(key); } catch {}
}

/**
 * Первый же таймаут/сбой облака помечает его мёртвым на всю сессию —
 * дальше сразу идём в localStorage, чтобы не ждать таймаут на каждом
 * последующем вызове.
 */
function markCloudDead(e) {
    if (!cloudIsDead) {
        cloudIsDead = true;
        console.warn('Облачное хранилище недоступно — используем localStorage:', e?.message || e);
    }
}
