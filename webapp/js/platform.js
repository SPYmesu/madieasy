/**
 * Платформенный адаптер. Один и тот же бандл WebApp запускается в четырёх
 * средах:
 *   - Telegram   — window.Telegram.WebApp с непустым initData;
 *   - VK Mini App — подписанные launch-параметры vk_app_id/vk_user_id/…
 *                   в query-строке + (обычно) window.vkBridge;
 *   - MAX        — window.WebApp (MAX Bridge) с непустым initData;
 *   - обычный браузер — ничего из вышеперечисленного.
 *
 * Здесь спрятаны все различия SDK. Остальной код (cache.js, router.js,
 * analytics.js, экраны) зовёт единый интерфейс и про Telegram/VK/MAX
 * ничего не знает.
 */

import { parseShareLink } from './share-link.js';

const TG = () => window.Telegram?.WebApp;
// Путь, с которым открыли страницу: main.js переписывает его на `/` до отправки app_started.
const LAUNCH_PATH = location.pathname;
const VKB = () => window.vkBridge;
const MAX = () => window.WebApp;

// --- определение среды --------------------------------------------------

function detectPlatform() {
    const tg = TG();
    // initData непустой только при реальном запуске внутри Telegram —
    // в браузере тот же SDK-скрипт грузится, но initData пустой.
    if (tg && typeof tg.initData === 'string' && tg.initData.length > 0) return 'telegram';
    // VK кладёт подписанные launch-параметры в query-строку.
    const qs = new URLSearchParams(location.search);
    if (qs.has('vk_app_id') || qs.has('vk_user_id')) return 'vk';
    // Вне MAX мостик тоже загружен, но данных запуска у него нет.
    if (MAX()?.initData) return 'max';
    return 'web';
}

export const platformName = detectPlatform();
export const isTelegram = platformName === 'telegram';
export const isVk = platformName === 'vk';
export const isMax = platformName === 'max';
export const isWeb = platformName === 'web';

/** Launch-параметры VK (vk_* + sign) из query-строки. null вне VK. */
export const vkLaunchParams = (() => {
    if (!isVk) return null;
    const out = {};
    for (const [k, v] of new URLSearchParams(location.search)) {
        if (k.startsWith('vk_') || k === 'sign') out[k] = v;
    }
    return out;
})();

/**
 * VK, запущенный на мобильном устройстве. В мобильном клиенте VK его
 * собственные кнопки (о приложении / закрыть) висят в правом верхнем
 * углу поверх нашей шапки; на десктопе VK их там нет. Определяем по
 * vk_platform (mobile_*, *_iphone/ipad/android, mvk_external и т.п.).
 */
export const isVkMobile = isVk && /mobile|iphone|ipad|android|mvk/i.test(vkLaunchParams?.vk_platform || '');

// --- общий таймаут ------------------------------------------------------

const CLOUD_TIMEOUT_MS = 1500;

function withTimeout(promise, ms, label) {
    return Promise.race([
        promise,
        new Promise((_, reject) => setTimeout(() => reject(new Error(`${label} timeout`)), ms)),
    ]);
}

// --- облачное хранилище -------------------------------------------------
//
// Единый низкоуровневый интерфейс поверх облака платформы. Все методы
// возвращают Promise и МОГУТ отклоняться (нет API / таймаут / ошибка) —
// оркестрацию фолбэка в localStorage и «облако сдохло на сессию» держит
// cache.js.
//
//   getItem(key)      -> string | null
//   setItem(key, val) -> void
//   removeItem(key)   -> void
//   getKeys()         -> string[]
//   getItems(keys)    -> { key: value }
//
// platform.hasCloud — есть ли облако в принципе (иначе cache.js сразу
// идёт в localStorage).

/** Telegram CloudStorage появился в Bot API 6.9. */
function tgCloudUsable() {
    const tg = TG();
    if (!tg?.CloudStorage) return false;
    if (typeof tg.isVersionAtLeast === 'function' && !tg.isVersionAtLeast('6.9')) return false;
    return true;
}

/**
 * Заворачивает callback-стиль Telegram CloudStorage в Promise с жёстким
 * таймаутом. Если callback так и не пришёл (привет, tdesktop 9.6) —
 * Promise отклоняется, и вызывающий честно идёт в localStorage.
 */
function tgCall(method, ...args) {
    const call = new Promise((resolve, reject) => {
        TG().CloudStorage[method](...args, (err, val) => (err ? reject(err) : resolve(val)));
    });
    return withTimeout(call, CLOUD_TIMEOUT_MS, `CloudStorage.${method}`);
}

const tgCloud = {
    async getItem(key) { return (await tgCall('getItem', key)) || null; },
    async setItem(key, value) { await tgCall('setItem', key, value); },
    async removeItem(key) { await tgCall('removeItem', key); },
    async getKeys() { return (await tgCall('getKeys')) || []; },
    async getItems(keys) { return (await tgCall('getItems', keys)) || {}; },
};

// VK-storage допускает в ключах только [a-zA-Z0-9_-], точки запрещены.
// Наши ключи вида `app.settings` санитизируем один раз здесь.
function vkKey(key) { return key.replace(/[^a-zA-Z0-9_-]/g, '_'); }

// У VK нет removeItem — «удаление» это запись пустой строки, и пустая
// строка же означает «ключа нет».
const vkCloud = {
    async getItem(key) {
        const r = await withTimeout(VKB().send('VKWebAppStorageGet', { keys: [vkKey(key)] }), CLOUD_TIMEOUT_MS, 'VKStorageGet');
        const item = r?.keys?.[0];
        return item && item.value !== '' ? item.value : null;
    },
    async setItem(key, value) {
        await withTimeout(VKB().send('VKWebAppStorageSet', { key: vkKey(key), value: String(value) }), CLOUD_TIMEOUT_MS, 'VKStorageSet');
    },
    async removeItem(key) {
        await withTimeout(VKB().send('VKWebAppStorageSet', { key: vkKey(key), value: '' }), CLOUD_TIMEOUT_MS, 'VKStorageSet');
    },
    async getKeys() {
        const r = await withTimeout(VKB().send('VKWebAppStorageGetKeys', { count: 1000, offset: 0 }), CLOUD_TIMEOUT_MS, 'VKStorageGetKeys');
        return r?.keys || [];
    },
    async getItems(keys) {
        const r = await withTimeout(VKB().send('VKWebAppStorageGet', { keys: keys.map(vkKey) }), CLOUD_TIMEOUT_MS, 'VKStorageGet');
        const out = {};
        for (const it of (r?.keys || [])) out[it.key] = it.value;
        return out;
    },
};

export const hasCloud = isTelegram ? tgCloudUsable() : (isVk && !!VKB());
export const cloud = isTelegram ? tgCloud : isVk ? vkCloud : null;

// --- кнопка «назад» -----------------------------------------------------
//
// Telegram и MAX дают нативную BackButton в шапке клиента. В VK и браузере
// нативной toggle-кнопки нет — но у экранов и так есть внутренняя
// стрелка «назад» в topBar (см. components.js topBar → onBack), поэтому
// тут no-op, ровно как это всегда работало в обычном браузере.

function tgBackButtonUsable() {
    const tg = TG();
    if (!tg?.BackButton) return false;
    if (typeof tg.isVersionAtLeast === 'function' && !tg.isVersionAtLeast('6.1')) return false;
    return true;
}

const NOOP_BACK = { show() {}, hide() {}, onClick() {} };

export const backButton = isTelegram
    ? {
        show() { if (tgBackButtonUsable()) TG().BackButton.show(); },
        hide() { if (tgBackButtonUsable()) TG().BackButton.hide(); },
        onClick(fn) { if (tgBackButtonUsable()) TG().BackButton.onClick(fn); },
    }
    : isMax
        ? {
            show() { MAX().BackButton.show(); },
            hide() { MAX().BackButton.hide(); },
            onClick(fn) { MAX().BackButton.onClick(fn); },
        }
        : NOOP_BACK;

// --- приложение MadiEasy -----------------------------------------------
//
// Навигатор в приложении — наш webapp в WebView, по экрану webapp на
// нативный экран. Переход на другой экран и «назад» с первого делает
// нативный стек: тогда работают системная «назад» и повторное нажатие на
// вкладку. Android даёт объект MadiEasyApp (addJavascriptInterface), iOS —
// обработчик сообщений madiEasy (WKScriptMessageHandler).

/**
 * Ссылки ведут на основное имя сайта, как и QR с сервера: у каждого домена
 * своё хранилище, и получатель ссылки на madieasy.spyme.su, зайдя потом на
 * madieasy.ru, считался бы вторым человеком. Локальный сервер – как есть.
 */
export const SHARE_ORIGIN = ['madieasy.ru', 'www.madieasy.ru', 'madieasy.spyme.su'].includes(location.hostname)
    ? 'https://madieasy.ru' : location.origin;

/** Страница открыта в WebView приложения: оно добавляет `?native=1`. */
export const isAppWebView = new URLSearchParams(location.search).get('native') === '1';

/** Версия мостика из `?bridge=` (webAppQuery в WebView.kt): 2 – есть share. Приложения 1.0.x его не передают. */
const bridgeVersion = Number(new URLSearchParams(location.search).get('bridge')) || 1;

export const appBridge = {
    get available() { return !!(window.MadiEasyApp || window.webkit?.messageHandlers?.madiEasy); },
    /** Системное «Поделиться» приложения: в WebView нет navigator.share. */
    get canShare() { return this.available && bridgeVersion >= 2; },
    share(text, url) {
        if (window.MadiEasyApp) window.MadiEasyApp.share(text, url);
        else window.webkit.messageHandlers.madiEasy.postMessage('share:' + url + '\n' + text);
    },
    open(hash) {
        if (window.MadiEasyApp) window.MadiEasyApp.open(hash);
        else window.webkit.messageHandlers.madiEasy.postMessage('open:' + hash);
    },
    back() {
        if (window.MadiEasyApp) window.MadiEasyApp.back();
        else window.webkit.messageHandlers.madiEasy.postMessage('back');
    },
};

// --- свайп «свернуть» ---------------------------------------------------
//
// Telegram сворачивает мини-приложение свайпом вниз — жест ловит сам
// клиент, страница его не видит. Там, где пальцем таскают карту, его
// выключаем (Bot API 7.7+). В MAX так же, в VK и браузере такого жеста нет.

export function setVerticalSwipes(enabled) {
    if (isMax) {
        (enabled ? MAX().enableVerticalSwipes() : MAX().disableVerticalSwipes()).catch(() => {});
        return;
    }
    const tg = isTelegram ? TG() : null;
    if (!tg || typeof tg.isVersionAtLeast !== 'function' || !tg.isVersionAtLeast('7.7')) return;
    try {
        if (enabled) tg.enableVerticalSwipes();
        else tg.disableVerticalSwipes();
    } catch {}
}

// --- прочее -------------------------------------------------------------

/** Инициализация SDK. Зовём один раз на старте. */
export async function ready() {
    if (isTelegram) {
        try { TG().ready(); } catch {}
        try { TG().expand(); } catch {}
        return;
    }
    if (isMax) {
        try { MAX().ready(); } catch {}
        return;
    }
    if (isVk && VKB()) {
        // VKWebAppInit уже вызван boot-пробой в index.html; дублируем на
        // случай прямого импорта, но НЕ ждём ответа — вне VK (и на старых
        // клиентах) промис может не зарезолвиться и подвесил бы бутстрап.
        try { VKB().send('VKWebAppInit'); } catch {}
        // Синхронизируем iOS-свайп «назад» с нашей hash-историей.
        try { VKB().send('VKWebAppSetSwipeSettings', { history: true }); } catch {}
    }
}

/**
 * Идентификатор пользователя для анонимной аналитики. В Telegram — из
 * initDataUnsafe, в MAX так же, в VK — из подписанных launch-параметров. Вне
 * мессенджера null (аналитика возьмёт UUID из хранилища).
 */
export function userId() {
    if (isTelegram) return TG()?.initDataUnsafe?.user?.id ?? null;
    if (isMax) {
        // Из исходной строки: MAX Bridge раскодирует её целиком до разбора, и «&» в имени обрывает данные.
        try { return JSON.parse(new URLSearchParams(MAX().initData).get('user')).id ?? null; } catch { return null; }
    }
    if (isVk) return vkLaunchParams?.vk_user_id ?? null;
    return null;
}

/**
 * Подписанный Telegram initData: по нему сервер проверяет, чьи настройки
 * уведомлений бота читает и меняет. Вне Telegram — null.
 */
export function telegramInitData() {
    return isTelegram ? TG()?.initData || null : null;
}

/**
 * Заголовок, по которому сервер узнаёт человека из соцсети, или null – открыто не в ней.
 * У каждой соцсети своя подпись; VK добавится сюда вместе с его ботом.
 */
export function socialAuth() {
    if (isMax) return { 'X-Max-Init-Data': MAX().initData };
    const initData = telegramInitData();
    return initData ? { 'X-Telegram-Init-Data': initData } : null;
}

/**
 * Разрешение боту писать пользователю. Открывшим мини-приложение по прямой
 * ссылке бот без него написать не может. Старые клиенты метода не знают —
 * тогда считаем, что разрешено: чат с ботом у них и так есть.
 */
export function requestBotWriteAccess() {
    const tg = TG();
    if (!tg?.requestWriteAccess) return Promise.resolve(true);
    return new Promise(resolve => {
        try { tg.requestWriteAccess(ok => resolve(!!ok)); } catch { resolve(true); }
    });
}

/** Запуск с иконки на главном экране, а не во вкладке браузера. */
export function isHomeScreenApp() {
    return window.matchMedia?.('(display-mode: standalone)').matches || navigator.standalone === true;
}

/** Короткий префикс для anonymousId: tg / vk / max / web. */
export function anonIdPrefix() {
    return isTelegram ? 'tg' : isVk ? 'vk' : isMax ? 'max' : 'web';
}

/**
 * Строка платформы для телеметрии, напр. "TgWeb …" / "VkMini …" / "MaxMini …". В WebView
 * приложения – "App …", с ярлыка на главном экране – "Pwa …": у старых версий
 * приложения id страницы `web-…`, и без префикса дашборд считал их браузером.
 */
export function platformLabel(userAgentSlice) {
    const prefix = isTelegram ? 'TgWeb' : isVk ? 'VkMini' : isMax ? 'MaxMini' : isAppWebView ? 'App' : isHomeScreenApp() ? 'Pwa' : 'Web';
    return `${prefix} ${userAgentSlice}`.trim();
}

/** Строка source для события app_started: tg-<platform> / vk-<platform> / max-<platform> / app / direct. */
export function startupSource() {
    if (isTelegram) return `tg-${TG()?.platform || 'unknown'}`;
    if (isVk) return `vk-${vkLaunchParams?.vk_platform || 'unknown'}`;
    if (isMax) return `max-${MAX().platform || 'unknown'}`;
    // Навигатор и новости внутри приложения — не заход из браузера.
    if (isAppWebView) return 'app';
    return 'direct';
}

/**
 * Метка источника браузерного захода для app_started. Осмыслена только
 * для source="direct": в мессенджерах referrer пустой/служебный, а `?ref=`
 * мы в tg/vk-ссылки не кладём. Приоритет — наш тег из `?ref=` (его мы
 * проставляем во внешние ссылки и QR-коды), иначе хост document.referrer
 * (органический заход), иначе null (прямой заход без источника).
 */
export function startupRef() {
    if (!isWeb) return null;
    // Короткая ссылка несёт метку в токене; main.js переписывает путь на `/`, поэтому берём стартовый.
    // Валидный токен решает и пустой меткой: дописанный `?ref=` его не подменяет.
    const short = parseShareLink(LAUNCH_PATH);
    const tag = short ? short.ref : new URLSearchParams(location.search).get('ref');
    if (tag) return tag.slice(0, 40);
    try {
        const host = document.referrer && new URL(document.referrer).hostname;
        if (host && host !== location.hostname) return host.slice(0, 40);
    } catch {}
    return null;
}

/** Deep-link payload вида "group-NNNN" / "teacher-NNNN" (или null). */
export function startParam() {
    if (isTelegram) return TG()?.initDataUnsafe?.start_param ?? null;
    if (isMax) return MAX().initDataUnsafe?.start_param ?? null;
    // В браузере — `?startapp=…`, как у ссылок Telegram: так открывают
    // приложение кнопки на страницах /raspisanie и /prepodavateli.
    if (isWeb) return new URLSearchParams(location.search).get('startapp');
    if (isVk) {
        // VK не несёт кастомный start_param, но payload можно передать во
        // фрагменте ссылки (vk.com/app<id>#group-NNNN).
        const h = location.hash.replace(/^#/, '');
        if (h.startsWith('group-')) return h;
    }
    return null;
}

/** Текущая системная тема — 'light' | 'dark'. Для themeMode === SYSTEM. */
export function colorScheme() {
    if (isVk) {
        const a = vkLaunchParams?.vk_appearance;
        if (a === 'dark' || a === 'light') return a;
    }
    return matchMedia('(prefers-color-scheme: dark)').matches ? 'dark' : 'light';
}

/** Подписка на смену системной темы. Возвращает функцию отписки. */
export function onColorSchemeChange(fn) {
    const mq = matchMedia('(prefers-color-scheme: dark)');
    const mqHandler = () => fn(colorScheme());
    mq.addEventListener?.('change', mqHandler);

    let vkHandler = null;
    if (isVk && VKB()) {
        // VK шлёт актуальную тему через VKWebAppUpdateConfig.
        vkHandler = (e) => {
            const data = e?.detail?.data;
            if (e?.detail?.type === 'VKWebAppUpdateConfig' && data) {
                const scheme = data.appearance
                    || (String(data.scheme || '').includes('dark') || data.scheme === 'space_gray' ? 'dark' : 'light');
                if (scheme === 'dark' || scheme === 'light') fn(scheme);
            }
        };
        VKB().subscribe(vkHandler);
    }
    return () => {
        mq.removeEventListener?.('change', mqHandler);
        if (vkHandler) VKB().unsubscribe?.(vkHandler);
    };
}

/** Тактильный отклик при long-press и т.п. */
export function haptic(style = 'medium') {
    if (isTelegram) {
        try { TG()?.HapticFeedback?.impactOccurred?.(style); } catch {}
        return;
    }
    if (isMax) {
        MAX().HapticFeedback.impactOccurred(style).catch(() => {});
        return;
    }
    if (isVk && VKB()) {
        VKB().send('VKWebAppTapticImpactOccurred', { style }).catch(() => {});
    }
}

/** Открыть внешнюю ссылку в браузере/встроенном вьювере платформы. */
export function openLink(url) {
    // Адреса частично приходят с сервера (сайты кафедр в nav-data): `javascript:`
    // и `data:` не открываем. Относительные (`/api/…`) — свои, они проходят.
    let parsed;
    try { parsed = new URL(url, location.href); } catch { return; }
    if (parsed.protocol !== 'https:' && parsed.protocol !== 'http:') return;
    if (isTelegram && TG()?.openLink) { TG().openLink(url); return; }
    if (isMax) { MAX().openLink(parsed.href); return; }
    window.open(url, '_blank');
}

