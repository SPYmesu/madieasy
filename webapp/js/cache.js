/**
 * Хранилище пользовательских данных. По умолчанию используем Telegram
 * CloudStorage — он синхронизируется между устройствами пользователя.
 * Если облако недоступно (нет API) или просто не отвечает,
 * прозрачно фолбэчим в localStorage.
 *
 * Из реальных проблем: tdesktop 9.6 рапортует, что CloudStorage есть,
 * но callback'и `getItem`/`setItem` иногда вообще не вызываются — и
 * весь бутстрап висит. Поэтому каждый облачный вызов оборачиваем в
 * жёсткий таймаут. Если он истёк — падаем на localStorage и помечаем
 * (на сессию), что облако ненадёжно, чтобы не ждать на каждом
 * следующем вызове.
 *
 * Все значения — строки. JSON.stringify делают вызывающие.
 */

const TG = () => window.Telegram?.WebApp;
const cloud = () => TG()?.CloudStorage;

let cloudIsDead = false;        // ставим в true при первом таймауте и больше не снимаем
const CLOUD_TIMEOUT_MS = 1500;

function cloudUsable() {
    if (cloudIsDead) return false;
    const tg = TG();
    if (!tg?.CloudStorage) return false;
    // CloudStorage появился в Bot API 6.9.
    if (typeof tg.isVersionAtLeast === 'function' && !tg.isVersionAtLeast('6.9')) return false;
    return true;
}

/**
 * Заворачивает callback-стиль вызова CloudStorage в Promise с жёстким
 * таймаутом. Если callback так и не пришёл (привет, tdesktop) —
 * Promise отклоняется, и вызывающий честно идёт в localStorage.
 */
function cloudCall(method, key, value) {
    return new Promise((resolve, reject) => {
        let done = false;
        const timer = setTimeout(() => {
            if (done) return;
            done = true;
            cloudIsDead = true;
            console.warn(`CloudStorage.${method}('${key}') timed out — using localStorage from now on`);
            reject(new Error('cloud timeout'));
        }, CLOUD_TIMEOUT_MS);
        const cb = (err, val) => {
            if (done) return;
            done = true;
            clearTimeout(timer);
            if (err) reject(err);
            else resolve(val);
        };
        try {
            if (method === 'setItem') cloud().setItem(key, value, cb);
            else if (method === 'removeItem') cloud().removeItem(key, cb);
            else cloud().getItem(key, cb);
        } catch (e) {
            done = true;
            clearTimeout(timer);
            reject(e);
        }
    });
}

export const store = {
    async get(key) {
        if (cloudUsable()) {
            try {
                const value = await cloudCall('getItem', key);
                return value || null;
            } catch {
                // упало — продолжим через localStorage. cloudCall сам логирует
                // таймаут на console.warn, остальные ошибки тут редкие и
                // ожидаемые (cloud временно отвалился).
            }
        }
        try { return localStorage.getItem(key); } catch { return null; }
    },

    async set(key, value) {
        if (cloudUsable()) {
            try {
                await cloudCall('setItem', key, value);
                try { localStorage.setItem(key, value); } catch {}
                return;
            } catch {
                // упало — продолжим через localStorage. cloudCall сам логирует
                // таймаут на console.warn, остальные ошибки тут редкие и
                // ожидаемые (cloud временно отвалился).
            }
        }
        try { localStorage.setItem(key, value); } catch {}
    },

    async remove(key) {
        if (cloudUsable()) {
            try { await cloudCall('removeItem', key); } catch {}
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
     * Считает занятость CloudStorage: общее количество ключей и
     * суммарный размер в байтах. Best-effort — если что-то пошло не
     * так, возвращает `null`. Нужно, чтобы заранее предупредить
     * пользователя «вы упёрлись в лимит Telegram», пока запись и
     * чтение не начали тихо ломаться.
     */
    async cloudUsage() {
        if (!cloudUsable() || typeof cloud().getKeys !== 'function') return null;
        const keys = await new Promise((resolve) => {
            let done = false;
            const t = setTimeout(() => { if (!done) { done = true; resolve([]); } }, CLOUD_TIMEOUT_MS);
            try {
                cloud().getKeys((err, ks) => {
                    if (done) return;
                    done = true; clearTimeout(t);
                    resolve(err ? [] : (ks || []));
                });
            } catch { done = true; clearTimeout(t); resolve([]); }
        });
        if (!keys.length) return { keys: 0, bytes: 0 };
        const items = await new Promise((resolve) => {
            let done = false;
            const t = setTimeout(() => { if (!done) { done = true; resolve({}); } }, CLOUD_TIMEOUT_MS);
            try {
                cloud().getItems(keys, (err, obj) => {
                    if (done) return;
                    done = true; clearTimeout(t);
                    resolve(err ? {} : (obj || {}));
                });
            } catch { done = true; clearTimeout(t); resolve({}); }
        });
        let bytes = 0;
        for (const k of keys) bytes += (items[k] || '').length;
        return { keys: keys.length, bytes };
    },
};
