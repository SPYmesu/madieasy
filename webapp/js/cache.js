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
 * Все значения — строки. JSON.stringify делают вызывающие.
 */

import { hasCloud, cloud } from './platform.js';

let cloudIsDead = false;        // ставим в true при первом таймауте и больше не снимаем

function cloudUsable() {
    return hasCloud && cloud != null && !cloudIsDead;
}

export const store = {
    async get(key) {
        if (cloudUsable()) {
            try {
                return await cloud.getItem(key);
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

    async remove(key) {
        if (cloudUsable()) {
            try { await cloud.removeItem(key); } catch (e) { markCloudDead(e); }
        }
        try { localStorage.removeItem(key); } catch {}
    },

    async getJson(key, fallback = null) {
        const raw = await this.get(key);
        if (!raw) return fallback;
        try { return JSON.parse(raw); } catch { return fallback; }
    },

    async setJson(key, value) {
        await this.set(key, JSON.stringify(value));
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
