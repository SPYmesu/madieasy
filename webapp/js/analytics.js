/**
 * Аналитика на стороне WebApp. По смыслу — JS-зеркало мобильного
 * AnalyticsClient. Пакетами шлёт события и ошибки на `/api/_events`
 * того же origin'а, чтобы сервер положил их в метрики
 * `app_errors_total` / `app_events_total` и в логи Loki.
 *
 * Правила те же, что и у мобильного клиента:
 *   - очередь только в памяти, ограничена 100 событиями;
 *   - отправка каждые 30 с, либо при накоплении 50 событий, либо по
 *     явному вызову flush();
 *   - при сетевой ошибке батч теряется (ретраев и replay'я через
 *     localStorage нет);
 *   - при opt-out очередь сразу сбрасывается.
 *
 * Анонимный идентификатор (детали среды — в platform.js):
 *   - в Telegram / VK / MAX — SHA-256 от id пользователя (`initDataUnsafe`
 *     либо `vk_user_id`), обрезанный до 16 hex-символов. Значение
 *     стабильно между переустановками. Это псевдоним, а не анонимизация:
 *     соль открыта, а id — число до ~2^33, так что перебором он
 *     восстанавливается. Поэтому доступ к Loki — только у владельца.
 *     Префикс `tg-` / `vk-` / `max-`.
 *   - вне мессенджера (обычный браузер) берём UUID из хранилища,
 *     префикс `web-`;
 *   - в WebView приложения — id самого приложения из адреса, а иконка
 *     на главном экране iOS при первом запуске берёт id Safari: человек
 *     не считается дважды (см. analytics-launch.js).
 */

import { store } from './cache.js';
import {
    userId, anonIdPrefix, platformLabel, startupSource, startupRef, isVk, isWeb, isAppWebView, isHomeScreenApp,
} from './platform.js';
import { launchAnalytics } from './analytics-launch.js';

const ENDPOINT = '/api/_events';
const MAX_QUEUE = 100;
const FLUSH_THRESHOLD = 50;
const FLUSH_INTERVAL_MS = 30_000;
const MAX_BATCH = 50;
const STORE_OPT_OUT  = 'app.analytics.optOut';
const STORE_ANON_ID  = 'app.analytics.anonId';

let _enabled = true;
// Отказ мог лежать в облаке, которое не ответило: тогда набранный текст никуда не пишем, пока тумблер
// не щёлкнут здесь. Весть из другой вкладки не довод: ею бывает и старое значение, прочитанное из облака.
let _textAllowed;       // undefined – настройку ещё не прочитали
const TYPED = ['navQuery', 'navFrom', 'navTo'];
// Заглушка до initAnalytics: события, поставленные раньше, ждут в очереди
// и уходят уже с настоящим id.
const BOOTSTRAP_ID = 'webapp-bootstrap';
let _anonymousId = BOOTSTRAP_ID;
let _appVersion = 'unknown';
let _buildNumber = 'unknown';
const _platform = platformLabel(navigator.userAgent.slice(0, 60));
const _queue = [];

let _flushTimer = null;
let _initialised = false;

async function hashHex(input) {
    // SubtleCrypto есть не во всех WebView. В частности, в старом
    // Telegram на Android < 7 её не было. Если API недоступно, считаем
    // обычный non-crypto djb2-подобный хэш: id и так восстанавливается
    // перебором (см. шапку), криптостойкость тут ничего не добавляет.
    if (!self.crypto?.subtle) {
        let h = 5381;
        for (let i = 0; i < input.length; i++) h = ((h << 5) + h + input.charCodeAt(i)) >>> 0;
        return h.toString(16).padStart(16, '0').slice(0, 16);
    }
    const bytes = new TextEncoder().encode(input);
    const buf = await self.crypto.subtle.digest('SHA-256', bytes);
    return Array.from(new Uint8Array(buf))
        .slice(0, 8)
        .map(b => b.toString(16).padStart(2, '0'))
        .join('');
}

function uuid4() {
    if (self.crypto?.randomUUID) return self.crypto.randomUUID();
    // Запасной вариант на Math.random. Криптостойкости не даёт, но и
    // не требуется — значение анонимное, коллизии нам не важны.
    return 'xxxxxxxx-xxxx-4xxx-yxxx-xxxxxxxxxxxx'.replace(/[xy]/g, c => {
        const r = (Math.random() * 16) | 0;
        const v = c === 'x' ? r : (r & 0x3) | 0x8;
        return v.toString(16);
    });
}

async function resolveAnonymousId(launchId) {
    const uid = userId();
    if (uid) return anonIdPrefix() + '-' + (await hashHex('madieasy:' + uid));
    // Id приложения приходит при каждом открытии WebView — в его хранилище не пишем.
    if (isAppWebView && launchId) return launchId;
    const existing = await store.getJson(STORE_ANON_ID, null);
    if (existing) return existing;
    const fresh = launchId || anonIdPrefix() + '-' + uuid4();
    await store.setJson(STORE_ANON_ID, fresh);
    return fresh;
}

/**
 * Safari на iOS: иконка на главном экране получит своё хранилище и без
 * этого завела бы новый id. Сервер отдаёт манифест с нашим id (или
 * отказом) в start_url — с ним иконка и запустится (StaticRoutes.kt).
 */
function pointManifestAtId() {
    // navigator.standalone есть только у Safari на iOS: false во вкладке, true у иконки.
    if (navigator.standalone !== false || !isWeb || isAppWebView) return;
    const link = document.querySelector('link[rel="manifest"]');
    if (link) link.href = '/manifest.webmanifest?' + (_enabled ? 'aid=' + encodeURIComponent(_anonymousId) : 'analytics=0');
}

function scheduleFlushTimer() {
    if (_flushTimer != null) return;
    _flushTimer = setInterval(() => { flush(); }, FLUSH_INTERVAL_MS);
}

function clearFlushTimer() {
    if (_flushTimer == null) return;
    clearInterval(_flushTimer);
    _flushTimer = null;
}

function enqueue(record) {
    if (!_enabled) return;
    if (_queue.length >= MAX_QUEUE) _queue.shift();   // выкидываем самое старое
    _queue.push(record);
    if (_queue.length >= FLUSH_THRESHOLD) flush();
}

const FLUSH_TIMEOUT_MS = 10_000;

export async function flush() {
    if (_queue.length === 0 || _anonymousId === BOOTSTRAP_ID) return;
    const batch = _queue.splice(0, MAX_BATCH);
    for (const r of batch) if (r.anonymousId === BOOTSTRAP_ID) r.anonymousId = _anonymousId;
    try {
        await fetch(ENDPOINT, {
            method: 'POST',
            headers: { 'Content-Type': 'application/json' },
            body: JSON.stringify(batch),
            // Аналог sendBeacon: не держим страничный спиннер,
            // запрос уходит «вдогонку».
            keepalive: true,
            // Переключение статистики ждёт этот запрос: зависший не должен держать его вечно.
            signal: globalThis.AbortSignal?.timeout?.(FLUSH_TIMEOUT_MS),
        });
    } catch {
        // Сеть отвалилась. В очередь не возвращаем — иначе при долгом
        // обрыве это превратится в бесконечный цикл. Телеметрия —
        // best-effort, потеря батча не критична.
    }
}

export function event(name, screen, extra) {
    enqueue({
        kind: 'event',
        app: 'webapp',
        appVersion: _appVersion,
        buildNumber: _buildNumber,
        platform: _platform,
        anonymousId: _anonymousId,
        ts: Date.now(),
        name: name?.slice(0, 60),
        screen: screen?.slice(0, 40),
        extra: filterExtra(extra),
    });
}

// Последние ошибки клиента — их прикладывает к себе форма «Сообщить об
// ошибке». Живут только в памяти вкладки и уходят на сервер, лишь если
// человек сам поставил галочку «приложить данные приложения».
const MAX_RECENT_ERRORS = 5;
const _recentErrors = [];

export function recentErrors() {
    return _recentErrors.slice();
}

export function error(err, screen, extra) {
    const e = err instanceof Error ? err : new Error(String(err));
    if (_recentErrors.length >= MAX_RECENT_ERRORS) _recentErrors.shift();
    _recentErrors.push(`${e.name || 'Error'}: ${(e.message || '').slice(0, 200)} @${screen || '?'}`);
    enqueue({
        kind: 'error',
        app: 'webapp',
        appVersion: _appVersion,
        buildNumber: _buildNumber,
        platform: _platform,
        anonymousId: _anonymousId,
        ts: Date.now(),
        screen: screen?.slice(0, 40),
        errorClass: (e.name || 'Error').slice(0, 80),
        errorMessage: (e.message || '').slice(0, 1024),
        stackTrace: (e.stack || '').slice(0, 4096),
        extra: filterExtra(extra),
    });
}

// Должен совпадать с серверным whitelist'ом — всё, чего здесь нет,
// сервер отбросит при приёме (см. EXTRA_WHITELIST в EventsRoute.kt).
const EXTRA_WHITELIST = new Set([
    'groupId', 'groupName', 'teacherId', 'teacherName', 'source', 'ref', 'count', 'lang',
    'screen', 'from', 'to', 'weekType', 'outcome',
    // Состояние тумблеров и настроек, тип сети и тема — сервер их принимает,
    // а без них webapp-половина дашбордов пустая. Например,
    // share_analytics_changed без `enabled` не говорит, включили или выключили.
    'network', 'theme', 'trigger', 'enabled',
    'notifEnabled', 'notifBefore', 'notifFirstLesson', 'notifAfterGap',
    'section', 'tab',
    // субъект расписания: заочная форма (Boolean) и выбранный преподаватель
    'extramural', 'teacher',
    // indoor-навигация
    'navFrom', 'navTo', 'navBuildings', 'navAccessible', 'navVertical',
    // поиск навигатора: введённый текст (личное вырезает сервер) и позиция выбранной подсказки (0 – Enter без выбора)
    'navQuery', 'navRank',
    // новости: slug + заголовок новости и время чтения в мс
    'newsSlug', 'newsTitle', 'readMs',
    // запуск webapp с главного экрана
    'standalone',
    // контакт, который человек сам оставил в форме «Сообщить об ошибке»
    'contact',
]);

/** Длиннее – вставленный в поиск текст: сервер его не примет, а раздутый пакет отклонит целиком. */
const MAX_EXTRA_STRING = 300;

function filterExtra(extra) {
    if (!extra || typeof extra !== 'object') return undefined;
    const out = {};
    for (const k of Object.keys(extra)) {
        if (_textAllowed === false && TYPED.includes(k)) continue;
        if (EXTRA_WHITELIST.has(k) && !(extra[k]?.length > MAX_EXTRA_STRING)) out[k] = extra[k];
    }
    return Object.keys(out).length ? out : undefined;
}

/** Экран без параметров: в адресе маршрута бывает набранный текст. */
const currentScreen = () => document.location.hash.split('?')[0] || '/';

/**
 * Подключает обработчики window.onerror и unhandledrejection, читает
 * opt-out и версию приложения, потом стартует очередь отправки.
 * Можно звать сколько угодно раз — повторный вызов ничего не сделает.
 */
export async function initAnalytics({ appVersion, buildNumber } = {}) {
    if (_initialised) return;
    _initialised = true;

    if (appVersion)  _appVersion  = appVersion;
    if (buildNumber) _buildNumber = buildNumber;

    // Адрес чистим до первого await: дальше main.js сам переписывает его (from/to → hash).
    const launch = launchAnalytics(location.search, { native: isAppWebView, standalone: isHomeScreenApp() });
    if (launch.search != null) history.replaceState(null, '', location.pathname + launch.search + location.hash);

    // Тумблер щёлкнули в другой вкладке. Слушаем до чтения: облако может отвечать секунды.
    if (!isAppWebView) store.watchJson(STORE_OPT_OUT, (off) => {
        if (!off && _saving) return;   // здесь тумблер щёлкнули позже, его выбор ещё записывается
        _wanted = _enabled = !off;
        if (off) { _queue.length = 0; clearFlushTimer(); } else scheduleFlushTimer();
    });

    // В WebView приложения своих настроек нет — отказ передаёт приложение.
    // Иконка iOS наследует выбор Safari, пока не сделает свой.
    let optOut = await store.getJson(STORE_OPT_OUT, null).catch(() => null);
    if (isAppWebView) optOut = launch.optOut;
    else if (optOut == null && launch.optOut) {
        optOut = true;
        store.setJson(STORE_OPT_OUT, true);
    }
    _enabled = !optOut && _wanted !== false;
    // Пока читали отказ, события уже могли накопиться: отправлять их нельзя.
    if (!_enabled) _queue.length = 0;
    // Разрешение в зеркале не довод: отказ могли сохранить с другого устройства.
    _textAllowed ??= !store.cloudLost(STORE_OPT_OUT);
    if (!_textAllowed) {
        for (const { extra } of _queue) for (const k of TYPED) delete extra?.[k];
    }

    // Хранилище или crypto.subtle недоступны — id на одну сессию, иначе
    // очередь так и ждала бы настоящего id.
    _anonymousId = await resolveAnonymousId(launch.id).catch(() => anonIdPrefix() + '-' + uuid4());
    pointManifestAtId();

    // Обработчики зовут error() и при выключенной аналитике: отправку
    // отсечёт enqueue(), а в память последних ошибок запись попадёт —
    // она нужна форме «Сообщить об ошибке», которая работает всегда.
    window.addEventListener('error', (evt) => {
        const err = evt.error || new Error(evt.message || 'unknown error');
        error(err, currentScreen(), {
            source: 'window.error',
        });
    });
    window.addEventListener('unhandledrejection', (evt) => {
        const reason = evt.reason;
        const err = reason instanceof Error
            ? reason
            : new Error(typeof reason === 'string' ? reason : JSON.stringify(reason));
        error(err, currentScreen(), {
            source: 'unhandledrejection',
        });
    });

    // Перед закрытием WebApp принудительно сбрасываем очередь —
    // чтобы последний батч не потерялся.
    window.addEventListener('pagehide', () => { flush(); });
    // Кнопка «Назад» в Telegram может скрыть страницу, не вызвав
    // pagehide на всех клиентах. `visibilitychange` срабатывает
    // надёжнее в обоих случаях.
    document.addEventListener('visibilitychange', () => {
        if (document.visibilityState === 'hidden') flush();
    });

    if (_enabled) scheduleFlushTimer();
    if (_enabled) reportStartup();
}

/**
 * Шлёт одно событие `app_started` со стартовыми атрибутами (тема,
 * язык, тип сети, использование CloudStorage). Зеркалит мобильный
 * App.kt LaunchedEffect — этот event даёт дашборду «Использование»
 * строку на каждую сессию WebApp.
 */
async function reportStartup() {
    try {
        // tg-<platform> / vk-<platform> / max-<platform> / app / direct — детали в platform.js.
        const source = startupSource();
        // Для direct-заходов: наш ?ref= из внешних ссылок/QR либо хост
        // referrer'а. Даёт разбивку браузерного трафика, который иначе
        // сваливается в один «direct».
        const ref = startupRef();
        const usage = await store.cloudUsage().catch(() => null);
        const coldStartMs = Math.round(performance.now());
        // Субъект расписания, под которым main.js хранит выбор. Несём его
        // с `app_started` — на эти атрибуты опираются продуктовые панели
        // (`name="app_started"` отсекает inline-выборы из бота и
        // одноразовые group_selected/teacher_selected). Зеркалит App.kt:
        // очная/заочная группа → groupName+extramural, препод → teacher.
        const subj = await store.getJson('app.selectedSubject', null).catch(() => null);
        const subjectExtra = {};
        if (subj?.kind === 'group' && Number.isFinite(subj.id)) {
            subjectExtra.groupId = subj.id; subjectExtra.groupName = subj.name; subjectExtra.extramural = false;
        } else if (subj?.kind === 'extramural') {
            subjectExtra.groupName = subj.name; subjectExtra.extramural = true;
        } else if (subj?.kind === 'teacher') {
            subjectExtra.teacher = subj.displayName;
        }
        // theme и lang здесь не для красоты: распределения тем и языков в
        // дашборде строятся именно по `app_started`, и без них webapp в
        // них не попадает вовсе — как и в мобильном App.kt.
        const settings = await store.getJson('app.settings', null).catch(() => null);
        event('app_started', undefined, {
            source,
            ...(ref ? { ref } : {}),
            count: coldStartMs,
            theme: settings?.themeMode || 'DARK',
            lang: settings?.language || 'ru',
            network: navigator.connection?.effectiveType || 'unknown',
            // Запуск с главного экрана как отдельное приложение.
            standalone: isHomeScreenApp(),
            ...subjectExtra,
        });
        // Размер CloudStorage отдаём отдельным событием — так его
        // можно строить независимо. У Telegram лимит ~4 КБ на ключ и
        // ~1024 ключей на пользователя, всё, что выше 80% от любого
        // из этих лимитов, заслуживает внимания.
        if (usage) {
            event('cloudstorage_size', undefined, {
                count: usage.bytes,
                source: isVk ? 'vk' : 'tg',
            });
        }
    } catch {}
}

// Переключения выполняются по очереди: выключение ждёт flush, и включение,
// пришедшее в это время, иначе перетёрла бы его концовка (_enabled=false при
// включённом тумблере — молчание до перезапуска).
let _toggleChain = Promise.resolve();
let _wanted;            // последнее положение тумблера, пока не трогали – undefined: включение из очереди не отменяет более поздний отказ
let _saving = 0;        // сколько положений тумблера ещё не записано

export function setShareAnalytics(enabled) {
    _wanted = enabled;
    _textAllowed = true;
    // Отказ действует сразу, а не когда запишется: неотправленное удаляется, как обещано в политике.
    if (!enabled) { _enabled = false; _queue.length = 0; }
    _saving++;
    _toggleChain = _toggleChain.catch(() => {}).then(() => applyShareAnalytics(enabled));
    return _toggleChain;
}

async function applyShareAnalytics(enabled) {
    try {
        // Включение, которое успели отменить здесь или в другой вкладке, сохранённый отказ не меняет.
        // Решаем в момент записи: до неё была очередь.
        await store.updateJson(STORE_OPT_OUT, saved => (enabled && !_wanted ? saved : !enabled));
    } finally { _saving--; }
    if (enabled) {
        if (!_wanted) return;
        _enabled = true;
        pointManifestAtId();
        scheduleFlushTimer();
        event('share_analytics_changed', 'Settings', { enabled: true });
        await flush();
    } else {
        // Уходит только сам отказ: приём открыт ровно на это событие.
        _enabled = true;
        event('share_analytics_changed', 'Settings', { enabled: false });
        _enabled = false;
        // До отправки: пока она идёт, другая вкладка может включить статистику и завести таймер заново.
        clearFlushTimer();
        await flush();
        pointManifestAtId();
    }
}

export function isShareAnalyticsEnabled() {
    return _enabled;
}

/** Можно ли серверу записать ввод из запроса. Пока сохранённый отказ не прочитан – нельзя. */
export function mayLogInput() {
    return _enabled && _textAllowed === true && _anonymousId !== BOOTSTRAP_ID;
}

/** «0.7.15-BETA (1757148000000)» — то же, что мобилка пишет в настройках. */
export function appVersionName() {
    return _appVersion;
}

/**
 * Отправляет отчёт формы «Сообщить об ошибке» — сразу и мимо очереди,
 * чтобы сказать человеку, дошло или нет. Уходит и при выключенной
 * аналитике: это осознанное действие, и кроме текста с приложенной
 * диагностикой мы ничего не отправляем.
 *
 * Текст обращения кладём в `errorMessage` (в Loki он становится
 * строкой лога), снимок состояния — в `stackTrace`; сервер хранит его
 * для события с именем `bug_report` так же, как стектрейс у ошибки.
 */
export async function sendBugReport({ text, screen, diagnostics, contact }) {
    const record = {
        kind: 'event',
        app: 'webapp',
        appVersion: _appVersion,
        buildNumber: _buildNumber,
        platform: _platform,
        anonymousId: _anonymousId,
        ts: Date.now(),
        name: 'bug_report',
        screen: (screen || '#/').slice(0, 40),
        errorMessage: String(text || '').slice(0, 1024),
        stackTrace: diagnostics ? String(diagnostics).slice(0, 4096) : undefined,
        extra: filterExtra(contact ? { contact: String(contact).slice(0, 100) } : null),
    };
    try {
        const res = await fetch(ENDPOINT, {
            method: 'POST',
            headers: { 'Content-Type': 'application/json' },
            body: JSON.stringify([record]),
        });
        return res.ok;
    } catch {
        return false;
    }
}
