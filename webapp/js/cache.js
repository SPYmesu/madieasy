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

import { hasCloud, cloud, userId, platformName, isTelegram, isVk } from './platform.js';

/** Кэши, которые читают несколько экранов. */
export const CACHE_KEYS = {
    // Расписание группы вместе с сессией (examState). В облако мессенджера
    // пишется кусками (см. setJson): неделя пар не влезает в один ключ.
    schedule: 'app.cachedSchedule',
    calendar: 'app.cachedCalendar',
    curriculum: 'app.cachedCurriculum',
};

let cloudIsDead = false;        // ставим в true при первом таймауте и больше не снимаем

// Избранные группы читает сам экран сравнения, а без облака они обходятся. Их сбой отключает от облака
// только их: иначе заметки и события до перезапуска остались бы на устройстве, и правка с другого
// устройства вытеснила бы их.
const OPTIONAL_KEYS = new Set(['app.favoriteGroups']);
const deadKeys = new Set();

// Офлайн-правка, которую облачная с другого устройства не вытесняет. Что из двух сделано позже, неизвестно,
// поэтому недосланный отказ от статистики сильнее любого разрешения: включить её снова можно, а отозвать
// отправленное нельзя.
const KEEPS_LOCAL = { 'app.analytics.optOut': 'true' };

/** Кусок значения для setJson. С запасом под лимит Telegram (~4096 символов на ключ). */
const CHUNK_SIZE = 3500;

function cloudUsable(key) {
    return hasCloud && cloud != null && !cloudIsDead && !deadKeys.has(key);
}

// localStorage может быть общим у нескольких аккаунтов мессенджера в одном приложении, а
// облако у каждого своё. Копия первого аккаунта лежит без приставки, как раньше, остальных –
// со своей: иначе досылка унесла бы заметки одного в облако другого.
// ponytail: копию из прежних версий забирает первый вошедший после обновления: чья она, не записано.
const OWNER_KEY = 'app.mirrorOwner';
const scope = (() => {
    // Номера у Telegram и VK свои и могут совпасть.
    const id = userId() == null ? null : `${platformName}${userId()}`;
    try {
        const owner = localStorage.getItem(OWNER_KEY);
        if (owner == null) {
            if (id != null) localStorage.setItem(OWNER_KEY, id);
            return '';
        }
        // Запуск без облака или без аккаунта в чужую копию тоже не пишет: её потом дослали бы.
        return owner === id ? '' : `${id ?? 'anon'}.`;
    } catch { return ''; }
})();

// Отметка документа (ключ setJson/remove или сырой ключ set), записанного без облака:
// { bases: отпечатки версий, которые в облаке могли остаться от нас, – та, поверх
// которой шла запись, и те, что мы пытались отправить; json: нарезан ли; doc: отпечаток
// того, что должно лежать в зеркале; prev: отметка версии, которая лежит там до этой записи }.
// Хранятся в localStorage: досылка идёт в следующей сессии с живым облаком.
// Отметка каждого документа лежит отдельно: общий список две вкладки, пишущие разные документы,
// затирали бы друг другу.
const DIRTY_PREFIX = `${scope}app.cloudDirty.`;

function dirtyMark(key) {
    try { return JSON.parse(localStorage.getItem(DIRTY_PREFIX + key)) ?? undefined; } catch { return undefined; }
}

/** Ключи всех документов с отметкой. */
function dirtyKeys() {
    try {
        return Array.from({ length: localStorage.length }, (_, i) => localStorage.key(i))
            .filter(k => k?.startsWith(DIRTY_PREFIX)).map(k => k.slice(DIRTY_PREFIX.length));
    } catch { return []; }
}

/** Ставит отметку `mark`, без неё – снимает. false – не поместилась, прежняя осталась. */
function setDirty(key, mark) {
    // Без облака в принципе зеркалу не с чем расходиться.
    if (!hasCloud || cloud == null) return true;
    const k = DIRTY_PREFIX + key;
    const json = mark ? JSON.stringify(mark) : null;
    // Перечитываем: хранилище, которое молча ничего не сохраняет, – тоже «не поместилась».
    try {
        if (json) localStorage.setItem(k, json); else localStorage.removeItem(k);
        return localStorage.getItem(k) === json;
    } catch { return false; }
}

// Номер последней правки документа, дошедшей с этого устройства до облака. Отметки у неё уже нет, а
// зеркало меняет и чтение: по ним не понять, правили ли документ, пока облако отвечало.
const EDIT_PREFIX = `${scope}app.cloudEdit.`;

function lastEdit(key) {
    try { return localStorage.getItem(EDIT_PREFIX + key); } catch { return null; }
}

function markEdit(key) {
    try { localStorage.setItem(EDIT_PREFIX + key, newGen()); } catch {}
}

/** Правка из зеркала дошла до облака. Номер – после отметки: в полном хранилище он займёт её место. */
function setDelivered(key) {
    setDirty(key, null);
    markEdit(key);
}

/**
 * Отметка версии, которая на самом деле лежит в зеркале: последней записи или, если страницу
 * закрыли раньше, чем она туда попала, – предыдущей.
 */
function mirroredMark(key, local) {
    const mark = dirtyMark(key);
    return local === undefined ? undefined : [mark, mark?.prev].find(m => m?.doc === fingerprint(local));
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
    get: async (k) => { try { return localStorage.getItem(scope + k); } catch { return null; } },
    // Ошибка (переполнение) нужна writeDoc: заголовок не переключится на недописанные куски.
    set: async (k, v) => { localStorage.setItem(scope + k, v); },
    remove: async (k) => { try { localStorage.removeItem(scope + k); } catch {} },
};

/**
 * Заголовок нарезанного документа `key.n` – «число кусков/отпечаток/поколение».
 * У каждой записи своё поколение: куски `key.<поколение>-0…` больше никто не займёт, и уборка
 * одного устройства не удалит только что записанное другим. Короткий документ и запись
 * старой версии лежат без поколения в `key.0…`, отпечатка у них нет.
 */
function parseHead(raw) {
    const [n, print = '', gen = ''] = String(raw ?? '').split('/');
    const count = parseInt(n, 10);
    return count > 0 ? { count, print, gen } : null;
}

const partKey = (key, gen, i) => (gen ? `${key}.${gen}-${i}` : `${key}.${i}`);

/** Имя поколения не повторяется: время записи и случайный хвост. */
const newGen = () => Date.now().toString(36) + Math.random().toString(36).slice(2, 6).padEnd(4, '0');

/** Режет документ на куски, не разрывая суррогатную пару: половинку эмодзи мессенджер заменил бы. */
function splitDoc(doc) {
    const parts = [];
    for (let from = 0; from < doc.length;) {
        let to = Math.min(from + CHUNK_SIZE, doc.length);
        if (to < doc.length && /[\uD800-\uDBFF]/.test(doc[to - 1])) to--;
        parts.push(doc.slice(from, to));
        from = to;
    }
    return parts;
}

/**
 * Документ целиком; записи до нарезки и сырые ключи лежат одним значением под `key`.
 * null – документа нет, undefined – он порван: кусок потерялся или не сходится отпечаток.
 */
async function readDoc(side, key) {
    // Вторая попытка: между чтением заголовка и кусков другое устройство могло
    // опубликовать новую версию и убрать старые куски.
    for (let attempt = 0; attempt < 2; attempt++) {
        const head = parseHead(await side.get(`${key}.n`));
        if (!head) return (await side.get(key)) || null;
        const parts = [];
        for (let i = 0; i < head.count; i++) {
            const part = await side.get(partKey(key, head.gen, i));
            if (!part) break;
            parts.push(part);
        }
        const doc = parts.join('');
        if (parts.length === head.count && (!head.print || fingerprint(doc) === head.print)) return doc;
    }
    return undefined;
}

/**
 * Пишет (doc == null – удаляет) документ на одну сторону; `json` – нарезая на куски.
 * Сначала ложатся куски нового поколения, потом одним вызовом переключается заголовок:
 * при обрыве в любой точке читатель видит целую версию, прежнюю или новую.
 */
async function writeDoc(side, key, doc, json) {
    if (!json) {
        if (doc == null) await side.remove(key); else await side.set(key, doc);
        return;
    }
    const old = parseHead(await side.get(`${key}.n`));
    if (doc == null) {
        // Цельная запись до нарезки – первой: без заголовка она бы всплыла.
        await side.remove(key);
        if (old) await side.remove(`${key}.n`);
    } else {
        const parts = splitDoc(doc);
        // Короткий документ живёт в `key.0`, его читает и прежняя версия webapp. Поверх
        // её же длинной записи туда нельзя: там первый кусок.
        // Заголовок пишется всегда: другое устройство могло уже переключить его на своё поколение.
        const short = parts.length === 1 && !(old && !old.gen && old.count > 1);
        const gen = short ? '' : newGen();
        const started = Date.now();
        try {
            for (let i = 0; i < parts.length; i++) await side.set(partKey(key, gen, i), parts[i]);
            // Страница могла заснуть посреди записи: через сутки куски уберёт другое устройство
            // (sweepCloud), и заголовок указал бы в пустоту. Лучше начать заново.
            if (Date.now() - started > 3600 * 1000) throw new Error('запись шла слишком долго');
            await side.set(`${key}.n`, `${parts.length}/${gen ? fingerprint(doc) : ''}/${gen}`);
        } catch (e) {
            // Переполненный localStorage: недописанные куски заняли бы последнее место. Общий
            // `key.0` не трогаем: в нём осталась прежняя версия.
            if (side === localSide && gen) for (let i = 0; i < parts.length; i++) await side.remove(partKey(key, gen, i));
            throw e;
        }
    }
    // Документ уже опубликован: сбой уборки – не сбой записи, остаток подберёт sweepCloud.
    try {
        for (let i = 0; i < (old?.count || 0); i++) {
            // `key.0` общий для коротких записей: его мог только что занять другой. После
            // удаления он тоже остаётся – без заголовка его никто не читает.
            if (!old.gen && i === 0) continue;
            await side.remove(partKey(key, old.gen, i));
        }
        if (doc != null && !old) await side.remove(key);
    } catch (e) {
        markCloudDead(key, e);
    }
}

// Когда это устройство впервые увидело каждое поколение: { 'ключ.поколение': мс }.
const SEEN_KEY = `${scope}app.cloudSeen`;

/**
 * Убирает из облака куски поколений, которые это устройство видит дольше суток, а заголовок
 * на них не ссылается: их оставили оборванные записи, а ключей у Telegram не больше 1024.
 * Срок – только по своим часам: у другого устройства они могут отставать, и его ещё
 * идущая запись показалась бы старой.
 */
async function sweepCloud() {
    if (!cloudUsable()) return;
    const now = Date.now();
    let seen = {};
    try { seen = JSON.parse(localStorage.getItem(SEEN_KEY)) || {}; } catch {}
    const known = {};
    const stale = [];
    for (const k of await cloud.getKeys()) {
        // В VK точки в ключах заменены подчёркиванием.
        const m = /^(.+)([._])([0-9a-z]{12})-\d+$/.exec(k);
        if (!m) continue;
        const id = `${m[1]}.${m[3]}`;
        known[id] = Math.min(seen[id] ?? now, now);
        if (now - known[id] > 24 * 3600 * 1000) stale.push({ k, head: `${m[1]}${m[2]}n`, gen: m[3] });
    }
    try { localStorage.setItem(SEEN_KEY, JSON.stringify(known)); } catch {}
    if (!stale.length) return;
    const heads = await cloud.getItems([...new Set(stale.map(x => x.head))]);
    for (const { k, head, gen } of stale) {
        // Пустой заголовок – документа нет, куски ничьи; не вернулся – не знаем, чьи они.
        if (heads[head] == null) continue;
        if (parseHead(heads[head])?.gen !== gen) await cloud.removeItem(k);
    }
}

let swept = null;
/** Уборка раз за сессию и по возможности: её сбой ничего не портит. */
const sweepOnce = () => swept ??= sweepCloud().catch(() => {});

/** Пишет документ в зеркало. false – не поместился, там осталась прежняя целая версия. */
async function mirror(key, doc, json) {
    if (doc === await readDoc(localSide, key)) return true;
    try { await writeDoc(localSide, key, doc, json); return true; } catch (e) {
        console.warn('Не записали в localStorage:', key, e?.message || e);
        return false;
    }
}

/**
 * В зеркало – версия, подтверждённая облаком. Не поместилась – прежнюю убираем: без отметки она
 * выглядела бы последней, и правка поверх неё затёрла бы то, что уже в облаке.
 */
async function refresh(key, doc, json) {
    if (!await mirror(key, doc, json)) await writeDoc(localSide, key, null, json);
}

/** Короткая очередь ключа: сверка отметки и запись зеркала, без ожидания облака. */
const brief = (key, fn) => queued(`${key}#`, fn);

/**
 * Запись документа: сразу в зеркало с отметкой, потом в облако, и отметка снимается. Зеркало не ждёт
 * очереди к облаку: страницу закроют, пока медленное отвечает, – правку дошлёт следующий запуск.
 * `make(local)` получает последнюю сохранённую на устройстве версию. `onStaged(placed)` – легла ли
 * новая на устройство, ещё до облака. false – никуда не легла.
 */
async function put(key, make, json, onStaged) {
    const { doc, print, placed, before } = await brief(key, async () => {
        const staged = await stage(key, make, json);
        onStaged?.(staged.placed);
        return staged;
    });
    if (!hasCloud || cloud == null) return placed;
    return queued(key, () => deliver(key, doc, print, json, placed, before));
}

/** Кладёт новую версию в зеркало. placed: false – не поместилась, там прежняя с прежней отметкой. */
async function stage(key, make, json) {
    const local = await readDoc(localSide, key);
    const doc = make(local);
    const print = fingerprint(doc);
    const before = dirtyMark(key);
    const prev = mirroredMark(key, local);
    const mark = {
        // Зеркало до записи – последняя версия облака, которую видело это устройство. Своя – тоже:
        // таймаут не значит, что запись не дошла.
        bases: [...new Set([...(before?.bases || []), fingerprint(local), print])], json, doc: print,
        prev: prev && { ...prev, prev: undefined },
    };
    // Без отметки зеркало не трогаем: следующий запуск заменил бы эту версию облачной.
    let placed = setDirty(key, mark);
    if (placed && !await mirror(key, doc, json)) {
        // В зеркале прежняя версия, а новая могла дойти до облака: досылка затёрла бы её старой.
        setDirty(key, before);
        placed = false;
    }
    return { doc, print, placed, before };
}

/** Отправляет в облако версию, которую `stage` положил в зеркало (`placed`) или не смог. */
async function deliver(key, doc, print, json, placed, before) {
    if (!cloudUsable(key)) return placed;
    // Пока ждали очереди, её уже дослали или сменили более новой – та уйдёт своей записью.
    if (placed && dirtyMark(key)?.doc !== print) return true;
    try {
        await writeDoc(cloudSide, key, doc, json);
    } catch (e) {
        markCloudDead(key, e);
        return placed;
    }
    await brief(key, async () => {
        const now = dirtyMark(key);
        if (now && now.doc !== (placed ? print : before?.doc)) {
            // В зеркале уже более новая правка: она дошлётся поверх этой версии.
            setDirty(key, { ...now, bases: [...new Set([...now.bases, print])] });
        } else {
            if (placed) setDelivered(key); else setDirty(key, null);
            await refresh(key, doc, json);
            // Правки в зеркале не было, и места мало: сначала она сама, номер – если останется.
            if (!placed) markEdit(key);
        }
    });
    return true;
}

/** Чтение документа: облако (с обновлением зеркала), без него – зеркало. */
async function getDoc(key, json) {
    if (cloudUsable(key)) {
        try {
            // До отметки: правка, отправленная между ними, в облаке уже есть.
            const edit = lastEdit(key);
            if (dirtyMark(key)) return (await sendDirty(key)) ?? null;
            const doc = await readDoc(cloudSide, key);
            // Пусто или порвано в облаке – смотрим зеркало: там последняя
            // целая версия или запись, сделанная до учёта офлайн-правок.
            if (doc != null) {
                const latest = await brief(key, async () => {
                    // Пока читали, здесь или в другой вкладке записали правку. Отметки может уже не быть:
                    // правка дошла до облака, а у нас в руках прежняя версия.
                    if (dirtyMark(key)) return (await readDoc(localSide, key)) ?? null;
                    if (lastEdit(key) !== edit) return (await readDoc(localSide, key)) ?? undefined;
                    await refresh(key, doc, json);
                    return doc;
                });
                // Правка есть только в облаке: её удалили или она не поместилась на устройстве.
                return latest === undefined ? (await readDoc(cloudSide, key)) ?? null : latest;
            }
        } catch (e) {
            markCloudDead(key, e);
        }
    }
    return (await readDoc(localSide, key)) ?? null;
}

/**
 * Досылает документ, записанный без облака, – целиком. Облако с тех пор
 * менялось (правка с другого устройства) – побеждает оно, офлайн-правка
 * уходит: версий для слияния нет. Исключение – KEEPS_LOCAL. Возвращает победившую версию – не из зеркала:
 * в переполненный localStorage она могла не записаться.
 */
async function sendDirty(key) {
    const saved = await brief(key, async () => {
        if (!dirtyMark(key)) return null;
        const local = await readDoc(localSide, key);
        return { ...dirtyMark(key), local, mark: mirroredMark(key, local) };
    });
    if (!saved) return await readDoc(localSide, key);
    // Нет mark – в зеркале не то, что записывали: досылать нечего.
    const { json, doc, local, mark } = saved;
    try {
        const remote = await readDoc(cloudSide, key);
        // Порванный документ узнаём по заголовку. Чужой не трогаем: его допишет
        // то устройство, а до тех пор здесь видна своя версия.
        const print = remote === undefined
            ? parseHead(await cloudSide.get(`${key}.n`))?.print
            : fingerprint(remote);
        // Пустое облако своё не затирает: getDoc в этом случае тоже верит зеркалу.
        const send = mark && (!print || mark.bases.includes(print) || local === KEEPS_LOCAL[key]);
        // До записи: брошенные куски могли занять все ключи, и досылка не прошла бы никогда.
        if (send) await sweepOnce();
        // Пока читали облако, другая вкладка могла записать новее: своя отметка стёрла бы её правку.
        const isOurs = () => dirtyMark(key)?.doc === doc;
        if (!isOurs()) return await readDoc(localSide, key);
        if (send) {
            setDirty(key, { ...mark, bases: [...new Set([...mark.bases, mark.doc])], prev: undefined });
            await writeDoc(cloudSide, key, local, mark.json);
            // Другая вкладка могла тем временем записать новее – её отметку не снимаем.
            if (dirtyMark(key)?.doc === mark.doc) setDelivered(key);
        } else if (remote !== undefined) {
            return await brief(key, async () => {
                if (!isOurs()) return await readDoc(localSide, key);
                // До зеркала: после него другая вкладка могла поставить уже свою отметку.
                setDirty(key, null);
                await refresh(key, remote, json);
                return remote;
            });
        }
    } catch (e) {
        markCloudDead(key, e);
    }
    return local;
}

/**
 * Одна операция с ключом на все вкладки. Дольше двух секунд не ждём: вкладку, которая держит
 * блокировку, система могла усыпить, а старт на этом стоять не должен. Тогда и там, где Web Locks
 * нет, остаются сверки отметок.
 */
async function locked(key, fn) {
    const locks = globalThis.navigator?.locks;
    if (!locks) return fn();
    const wait = new AbortController();
    const timer = setTimeout(() => wait.abort(), 2000);
    let entered = false;
    try {
        return await locks.request(`madieasy.${scope}${key}`, { signal: wait.signal }, () => {
            entered = true;
            clearTimeout(timer);
            return fn();
        });
    } catch (e) {
        if (entered) throw e;
        return fn();
    } finally {
        clearTimeout(timer);
    }
}

/** Значение setJson из документа; undefined – документа нет или он не разбирается. */
function parseDoc(doc) {
    try { return JSON.parse(doc) ?? undefined; } catch { return undefined; }
}

/** Очередь операций с документом по ключу. */
const queues = new Map();

/**
 * Чтение, запись и досылка одного ключа идут строго по очереди: каждая – это
 * несколько вызовов, и параллельные перемешали бы версии или записали старую
 * поверх новой, а для заметок это потеря данных.
 */
async function queued(key, fn) {
    const previous = queues.get(key) || Promise.resolve();
    const next = previous.catch(() => {}).then(() => locked(key, fn));
    queues.set(key, next);
    try { return await next; } finally { if (queues.get(key) === next) queues.delete(key); }
}

export const store = {
    /** Досылает все документы, записанные без облака в прошлых сессиях. */
    async flushDirty() {
        for (const key of dirtyKeys()) {
            if (!cloudUsable()) return;
            // Пока ждали очереди, облако могло отказать на этом ключе: отметка дождётся следующего запуска.
            await queued(key, () => (cloudUsable(key) ? sendDirty(key) : undefined));
        }
        await sweepOnce();
    },

    /** Облако есть, но в этой сессии не отвечает: прочитанное – копия с устройства. */
    cloudLost() {
        return hasCloud && cloud != null && cloudIsDead;
    },

    /** Пометка только на этом устройстве, без облака и сразу: переживает закрытие страницы. */
    getMark(key) {
        try { return JSON.parse(localStorage.getItem(scope + key)); } catch { return null; }
    },

    setMark(key, value) {
        try {
            if (value == null) localStorage.removeItem(scope + key);
            else localStorage.setItem(scope + key, JSON.stringify(value));
        } catch {}
    },

    /**
     * Значение setJson из зеркала, без облака; null – удалено здесь и ждёт досылки,
     * undefined – копии нет, что в облаке, неизвестно.
     */
    async localJson(key) {
        const doc = await readDoc(localSide, key);
        if (doc == null) return doc === null && mirroredMark(key, doc) ? null : undefined;
        return parseDoc(doc);
    },

    /** Сырое значение одного ключа. */
    get(key) {
        return queued(key, () => getDoc(key, false));
    },

    set(key, value) {
        return put(key, () => value, false);
    },

    /** Убирает и сам ключ, и все его куски. */
    remove(key) {
        return put(key, () => null, true);
    },

    async getJson(key, fallback = null) {
        const raw = await queued(key, () => getDoc(key, true));
        if (!raw) return fallback;
        try { return JSON.parse(raw); } catch { return fallback; }
    },

    setJson(key, value) {
        return put(key, () => JSON.stringify(value) ?? 'null', true);
    },

    /**
     * Правит значение setJson: `change` получает последнее сохранённое на устройстве, в том числе
     * другой вкладкой, и возвращает новое. undefined – копии здесь нет. `onStaged` – как у `put`.
     */
    updateJson(key, change, onStaged) {
        return put(key, doc => JSON.stringify(change(parseDoc(doc))) ?? 'null', true, onStaged);
    },

    /**
     * Облако у аккаунта есть, но отсюда не читается: не отвечает или клиент для него старый.
     * Значение getJson тогда могло устареть: с другого устройства его меняли.
     */
    cloudLost(key) { return (isTelegram || isVk) && !cloudUsable(key); },

    /** Зовёт `onValue`, когда значение setJson записала другая вкладка. */
    watchJson(key, onValue) {
        globalThis.addEventListener?.('storage', async e => {
            // Короткий документ меняет только `.0`, длинный – только заголовок.
            if (e.key !== `${scope}${key}.0` && e.key !== `${scope}${key}.n`) return;
            const value = await this.localJson(key);
            if (value !== undefined) onValue(value);
        });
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
 * Сохранённое расписание группы `group` или null. Узнаём её по имени: прежний id мог достаться
 * другой группе. В записях прежних версий имени нет – только id.
 */
export async function cachedScheduleOf(group) {
    const c = await store.getJson(CACHE_KEYS.schedule, null).catch(() => null);
    return c && group && (c.groupName ? c.groupName === group.name : c.groupId === group.id) ? c : null;
}

/**
 * Первый же таймаут/сбой облака помечает его мёртвым на всю сессию —
 * дальше сразу идём в localStorage, чтобы не ждать таймаут на каждом
 * последующем вызове. Сбой на ключе из OPTIONAL_KEYS – только для него самого.
 */
function markCloudDead(key, e) {
    if (OPTIONAL_KEYS.has(key)) {
        deadKeys.add(key);
        console.warn('Облачное хранилище не ответило, до перезапуска без него:', key, e?.message || e);
    } else if (!cloudIsDead) {
        cloudIsDead = true;
        console.warn('Облачное хранилище недоступно — используем localStorage:', e?.message || e);
    }
}
