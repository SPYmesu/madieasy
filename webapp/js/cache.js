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

// Документы (ключ setJson/remove или сырой ключ set), записанные без облака:
// ключ → { base: отпечаток версии облака, поверх которой шла запись; json: нарезан ли }.
// Хранятся в localStorage: досылка идёт в следующей сессии с живым облаком.
const DIRTY_KEY = 'app.cloudDirty';

function dirtyDocs() {
    try {
        const v = JSON.parse(localStorage.getItem(DIRTY_KEY));
        return v && typeof v === 'object' && !Array.isArray(v) ? v : {};
    } catch { return {}; }
}

/** Без `mark` снимает отметку; повторная отметка хранит первую базу – с неё правки и начались. */
function setDirty(key, mark) {
    // Без облака в принципе зеркалу не с чем расходиться.
    if (!hasCloud || cloud == null) return;
    const docs = dirtyDocs();
    if (mark ? key in docs : !(key in docs)) return;
    if (mark) docs[key] = mark; else delete docs[key];
    try { localStorage.setItem(DIRTY_KEY, JSON.stringify(docs)); } catch {}
}

/** Отпечаток документа для сравнения версий; '' – документа нет. */
function fingerprint(doc) {
    if (doc == null) return '';
    let h = 5381;
    for (let i = 0; i < doc.length; i++) h = (Math.imul(h, 33) ^ doc.charCodeAt(i)) >>> 0;
    return `${doc.length}:${h.toString(36)}`;
}

const cloudSide = {
    get: async (k) => (await cloud.getItem(k)) || null,
    set: (k, v) => cloud.setItem(k, v),
    remove: (k) => cloud.removeItem(k),
};
const localSide = {
    get: async (k) => { try { return localStorage.getItem(k); } catch { return null; } },
    set: async (k, v) => { try { localStorage.setItem(k, v); } catch {} },
    remove: async (k) => { try { localStorage.removeItem(k); } catch {} },
};

/**
 * Документ целиком: `key.n` – «число кусков/отпечаток», `key.0…key.N-1` – сами куски;
 * записи до нарезки и сырые ключи лежат одним значением под `key`.
 * null – документа нет, undefined – он порван: кусок потерялся или куски от
 * разных записей (оборванная перезапись), отпечаток тогда не сходится.
 */
async function readDoc(side, key) {
    const head = await side.get(`${key}.n`);
    const count = parseInt(head, 10);
    if (!Number.isFinite(count) || count <= 0) return (await side.get(key)) || null;
    const parts = [];
    for (let i = 0; i < count; i++) {
        const part = await side.get(`${key}.${i}`);
        if (!part) return undefined;
        parts.push(part);
    }
    const doc = parts.join('');
    // Заголовок без отпечатка – запись старой версии, сверять не с чем.
    const expected = String(head).split('/')[1];
    return expected && fingerprint(doc) !== expected ? undefined : doc;
}

/** Пишет (doc == null – удаляет) документ на одну сторону; `json` – нарезая на куски. */
async function writeDoc(side, key, doc, json) {
    if (!json) {
        if (doc == null) await side.remove(key); else await side.set(key, doc);
        return;
    }
    const previous = parseInt(await side.get(`${key}.n`), 10) || 0;
    const parts = [];
    if (doc != null) {
        for (let i = 0; i < doc.length; i += CHUNK_SIZE) parts.push(doc.slice(i, i + CHUNK_SIZE));
        // parseInt старых версий читает из «N/отпечаток» только число кусков.
        await side.set(`${key}.n`, `${parts.length}/${fingerprint(doc)}`);
        for (let i = 0; i < parts.length; i++) await side.set(`${key}.${i}`, parts[i]);
    }
    // Хвост от прошлой, более длинной записи убираем – иначе он висит
    // в облаке и занимает ключи (у Telegram их не больше 1024).
    for (let i = parts.length; i < previous; i++) await side.remove(`${key}.${i}`);
    if (doc == null && previous) await side.remove(`${key}.n`);
    // Цельная запись до нарезки: при нарезанной она лишняя и всплыла бы,
    // если куски потеряются.
    if (doc == null || !previous) await side.remove(key);
}

/** Запись документа: в облако и зеркало, без облака – в зеркало с отметкой. */
async function putDoc(key, doc, json) {
    // Идущая досылка этого документа закончится раньше: её поздний ответ
    // со старым значением иначе лёг бы в облако поверх новой записи.
    await syncing.get(key);
    if (cloudUsable()) {
        try {
            await writeDoc(cloudSide, key, doc, json);
            await writeDoc(localSide, key, doc, json);
            setDirty(key);
            return;
        } catch (e) {
            markCloudDead(e);
        }
    }
    // База – зеркало до записи: последняя версия облака, которую видело это устройство.
    setDirty(key, { base: fingerprint(await readDoc(localSide, key)), json });
    await writeDoc(localSide, key, doc, json);
}

/** Чтение документа: облако (с обновлением зеркала), без него – зеркало. */
async function getDoc(key, json) {
    if (cloudUsable()) {
        try {
            if (key in dirtyDocs()) await syncDoc(key);
            if (!(key in dirtyDocs())) {
                const doc = await readDoc(cloudSide, key);
                // Пусто или порвано в облаке – смотрим зеркало: там последняя
                // целая версия или запись, сделанная до учёта офлайн-правок.
                if (doc != null) {
                    await writeDoc(localSide, key, doc, json);
                    return doc;
                }
            }
        } catch (e) {
            markCloudDead(e);
        }
    }
    const local = await readDoc(localSide, key);
    return local === undefined ? null : local;
}

// Идущие досылки по ключу документа.
const syncing = new Map();

function syncDoc(key) {
    let p = syncing.get(key);
    if (!p) {
        p = sendDirty(key).finally(() => syncing.delete(key));
        syncing.set(key, p);
    }
    return p;
}

/**
 * Досылает документ, записанный без облака, – целиком. Облако с тех пор
 * менялось (правка с другого устройства) – побеждает оно, офлайн-правка
 * уходит: версий для слияния нет. Порванный документ в облаке – наша же
 * оборванная запись, его заменяем.
 */
async function sendDirty(key) {
    const mark = dirtyDocs()[key];
    if (!mark) return;
    try {
        const remote = await readDoc(cloudSide, key);
        const local = await readDoc(localSide, key);
        if (local === undefined) {
            // Зеркало порвано (например, переполнен localStorage): досылать нечего,
            // а удалять облачную копию нельзя – берём её.
            if (remote !== undefined) await writeDoc(localSide, key, remote, mark.json);
        } else if (remote === undefined || fingerprint(remote) === mark.base) {
            await writeDoc(cloudSide, key, local, mark.json);
        } else {
            await writeDoc(localSide, key, remote, mark.json);
        }
        setDirty(key);
    } catch (e) {
        markCloudDead(e);
    }
}

/** Очередь записей документа по ключу. */
const writeQueues = new Map();

/**
 * Записи одного ключа идут строго по очереди: запись – это несколько
 * вызовов, и две параллельные (кэш расписания пишется без await) перемешали
 * бы куски – getJson вернул бы fallback, а для заметок это потеря данных.
 */
async function queued(key, fn) {
    const previous = writeQueues.get(key) || Promise.resolve();
    const next = previous.catch(() => {}).then(fn);
    writeQueues.set(key, next);
    try { await next; } finally { if (writeQueues.get(key) === next) writeQueues.delete(key); }
}

export const store = {
    /** Досылает все документы, записанные без облака в прошлых сессиях. */
    async flushDirty() {
        for (const key of Object.keys(dirtyDocs())) {
            if (!cloudUsable()) return;
            await syncDoc(key);
        }
    },

    /** Сырое значение одного ключа. */
    get(key) {
        return getDoc(key, false);
    },

    set(key, value) {
        return queued(key, () => putDoc(key, value, false));
    },

    /** Убирает и сам ключ, и все его куски. */
    remove(key) {
        return queued(key, () => putDoc(key, null, true));
    },

    async getJson(key, fallback = null) {
        const raw = await getDoc(key, true);
        if (!raw) return fallback;
        try { return JSON.parse(raw); } catch { return fallback; }
    },

    setJson(key, value) {
        return queued(key, () => putDoc(key, JSON.stringify(value) ?? 'null', true));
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
