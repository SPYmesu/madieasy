/**
 * User-data persistence. Telegram CloudStorage is preferred (synced across
 * the user's devices) with localStorage as a transparent fallback when the
 * cloud API isn't supported or never responds.
 *
 * Observed in the wild: tdesktop 9.6 advertises CloudStorage but
 * `getItem`/`setItem` callbacks sometimes never fire, hanging the entire
 * bootstrap. Every cloud call below is therefore wrapped in a short
 * per-operation timeout — on expiry we transparently fall back to
 * localStorage and remember (for this session) that the cloud is unreliable
 * so we don't keep waiting on every subsequent call.
 *
 * All values are strings — callers JSON.stringify before set.
 */

const TG = () => window.Telegram?.WebApp;
const cloud = () => TG()?.CloudStorage;

let cloudIsDead = false;        // flipped on first timeout, never reset
const CLOUD_TIMEOUT_MS = 1500;

function cloudUsable() {
    if (cloudIsDead) return false;
    const tg = TG();
    if (!tg?.CloudStorage) return false;
    // CloudStorage landed in Bot API 6.9.
    if (typeof tg.isVersionAtLeast === 'function' && !tg.isVersionAtLeast('6.9')) return false;
    return true;
}

/**
 * Wraps the callback-style CloudStorage call in a Promise with a hard
 * timeout. If the callback never fires (looking at you, tdesktop), the
 * Promise rejects and the caller falls back to localStorage.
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
            } catch (e) {
                // fall through to localStorage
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
            } catch (e) {
                // fall through to localStorage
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
};
