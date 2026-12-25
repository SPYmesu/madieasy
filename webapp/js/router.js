/**
 * Хэш-роутер со стеком переходов в стиле Compose. Список роутов
 * зеркалит мобильный NavRoutes.kt — правила синхронизации в
 * `webapp/README.md`.
 *
 *   #/                       ← начальный (на лету решаем: Schedule или GroupSelection)
 *   #/groups
 *   #/schedule
 *   #/settings
 *   #/settings/appearance
 *   #/settings/appearance/editor
 *   #/settings/calendar
 *   #/settings/calendar/setup
 *   #/settings/curriculum
 *   #/settings/curriculum/setup
 *   #/settings/exams
 *   #/settings/teacher-search?q=...
 *   #/settings/teacher/{id}?name=...
 *   #/settings/compare
 *   #/settings/compare/group?id=...&name=...
 *   #/settings/room
 *   #/settings/privacy
 *   #/news
 *   #/news/{slug}
 *   #/ratings
 *   #/materials?kafedra=...
 *   #/rollcall                      ← только в соцсети с ботом, в приложении нет
 *   #/rollcall/{chat}[/students|/history|/history/{id}]
 */

import { event as analyticsEvent } from './analytics.js';
import { backButton, appBridge } from './platform.js';

const screens = new Map(); // pattern -> { render(params) -> Promise<HTMLElement>, name }
const before  = []; // массив хуков (route) -> void | Promise<void>, дёргаются перед рендером

/**
 * `name` — имя экрана для аналитики, то же, что мобилка передаёт в
 * TrackScreenView("X"): иначе панель «Использование разделов» в аналитике
 * разделит `#/schedule` и `Schedule` на две колонки.
 */
export function registerScreen(pattern, render, name) {
    screens.set(pattern, { render, name });
}

export function onBeforeRoute(fn) {
    before.push(fn);
}

// Стеки вкладок нижней панели (tab-stacks.js). Пока их нет (внутри
// приложения панель рисует натив) — обычная история браузера.
let tabs = null;
// История браузера при стеках — только сигнал «назад»: поверх текущей
// записи лежит её копия-ловушка, «назад» браузера снимает её, и мы
// показываем предыдущий экран вкладки сами.
let trapArmed = false;
// Хэш, который мы поставили сами: его hashchange — не новый переход.
let ownHash = null;
const TABS_KEY = 'app.tabStacks';

export function useTabStacks(stacks) {
    tabs = stacks;
}

export function tabStacks() {
    return tabs;
}

function show(hash) {
    ownHash = hash;
    history.replaceState(history.state, '', hash);
    try { sessionStorage.setItem(TABS_KEY, JSON.stringify(tabs)); } catch {}
    if (tabs.canGoBack() && !trapArmed) {
        // Запись под ловушкой помечаем: «назад» браузера ведёт именно на неё,
        // а переход по ссылке даёт запись без пометки.
        history.replaceState({ base: true }, '', hash);
        history.pushState({ trap: true }, '', hash);
        trapArmed = true;
    }
    renderCurrent();
}

export function savedTabStacks() {
    try { return JSON.parse(sessionStorage.getItem(TABS_KEY)); } catch { return null; }
}

/** Нажатие на вкладку нижней панели. */
export function switchTab(tab) {
    show(tabs.select(tab));
}

/** Новый корень вкладки (сменили действие кнопки в центре). */
export function resetTab(tab, hash) {
    tabs.setRoot(tab, hash);
    // Не текущая вкладка: show() не вызовется, а перезагрузка иначе вернёт старый корень.
    if (tabs.tab === tab) show(tabs.select(tab));
    else try { sessionStorage.setItem(TABS_KEY, JSON.stringify(tabs)); } catch {}
}

/** Экран сам уточнил свой адрес (маршрут навигатора) — без перерисовки. */
export function replaceHash(hash) {
    if (location.hash === hash) return;
    if (tabs) {
        tabs.replace(hash);
        ownHash = hash;
        try { sessionStorage.setItem(TABS_KEY, JSON.stringify(tabs)); } catch {}
    }
    history.replaceState(history.state, '', hash);
}

/** Есть ли куда вернуться: в приложении об этом говорит само приложение (`back=1`). */
export function canGoBack() {
    if (tabs) return tabs.canGoBack();
    if (appBridge.available) return new URLSearchParams(location.search).get('back') === '1';
    return history.length > 1;
}

export function navigate(hash, { replace = false } = {}) {
    if (!hash.startsWith('#')) hash = '#' + hash;
    if (tabs) {
        if (replace) tabs.replace(hash); else tabs.push(hash);
        show(tabs.current());
        return;
    }
    if (appBridge.available && !replace) {
        appBridge.open(hash);
        return;
    }
    if (location.hash === hash) {
        renderCurrent();
    } else if (replace) {
        // Экран, с которого уходят навсегда (выбор группы), не должен
        // оставаться в истории: иначе «назад» с расписания возвращает
        // в него. Мобилка чистит бэкстек тем же образом.
        history.replaceState(null, '', hash);
        renderCurrent();
    } else {
        location.hash = hash;
    }
}

export function back() {
    if (!tabs) {
        if (appBridge.available) appBridge.back(); else history.back();
        return;
    }
    const prev = tabs.back();
    if (prev) {
        show(prev);
    } else {
        // С корня расписания возвращаться в приложении некуда — отдаём
        // «назад» браузеру (снимаем ловушку, если она есть).
        if (trapArmed) { trapArmed = false; history.go(-2); } else history.back();
    }
}

export function parseHash() {
    let raw = location.hash.replace(/^#/, '');
    // Telegram WebApp кладёт свои SDK-параметры в фрагмент URL без
    // ведущего слэша (tgWebAppData=…&tgWebAppVersion=…&tgWebAppThemeParams=…).
    // Эти данные нам не нужны — те же значения уже доступны через
    // Telegram.WebApp.initDataUnsafe. Поэтому, если фрагмент не
    // похож на наш роут, считаем его за корень.
    if (!raw.startsWith('/')) raw = '/';
    const [pathPart, qs = ''] = raw.split('?');
    const params = {};
    if (qs) {
        for (const [k, v] of new URLSearchParams(qs)) params[k] = v;
    }
    return { path: pathPart, params };
}

function matchRoute({ path, params }) {
    for (const [pattern, { render, name }] of screens.entries()) {
        // В паттернах допустимы плейсхолдеры вида "{id}".
        const placeholders = [];
        const re = '^' + pattern.replace(/\{(\w+)\}/g, (_, name) => {
            placeholders.push(name);
            return '([^/]+)';
        }) + '$';
        const m = path.match(new RegExp(re));
        if (m) {
            const out = { ...params };
            // Битый адрес (`#/news/%E0`) не должен ронять рендер — берём как есть.
            placeholders.forEach((name, idx) => {
                try { out[name] = decodeURIComponent(m[idx + 1]); } catch { out[name] = m[idx + 1]; }
            });
            return { render, params: out, pattern, name };
        }
    }
    return null;
}

const ROOT_ID = 'app';
let currentEl = null;
// Номер текущего рендера. Рендер экрана асинхронный, и пока он идёт,
// роут может смениться — из хука, из редиректа `/`, из быстрого тапа по
// вкладкам. Тогда мы получаем два монтирования подряд, и последним в DOM
// остаётся тот, чей рендер завершился позже, а не тот, куда ушёл роут.
let renderSeq = 0;

/** Номер показа: меняется с любым переходом, даже на тот же адрес. По нему экран узнаёт, что из него ушли. */
export const currentVisit = () => renderSeq;

async function renderCurrent() {
    const seq = ++renderSeq;
    const route = parseHash();
    window.__push?.('route: ' + route.path);
    for (const fn of before) {
        try { await fn(route); } catch (e) { console.error('before route hook failed', e); }
    }
    const match = matchRoute(route);
    if (!match) {
        window.__push?.('no route match: ' + route.path);
        return;
    }
    const root = document.getElementById(ROOT_ID);
    let next;
    try {
        next = await match.render(match.params);
    } catch (e) {
        window.__push?.('render FAIL: ' + (e?.stack || e?.message || e));
        return;
    }
    if (seq !== renderSeq) {
        window.__push?.('render stale, dropping: ' + route.path);
        dispose(next);
        return;
    }
    window.__push?.('render ok, mounting');
    if (currentEl) {
        currentEl.classList.add('screen-exit');
        next.classList.add('screen-enter');
        root.appendChild(next);
        requestAnimationFrame(() => next.classList.remove('screen-enter'));
        const prev = currentEl;
        setTimeout(() => { dispose(prev); try { prev.remove(); } catch {} }, 320);
    } else {
        root.replaceChildren(next);
    }
    currentEl = next;
    // Листается окно, оно общее: без сброса новый экран открылся бы прокрученным, как прежний.
    window.scrollTo(0, 0);
    updateBackButton();
    // Зеркалит мобильный TrackScreenView — одно событие на каждую
    // навигацию, чтобы панель «Использование разделов» в аналитике
    // могла считать открытия по экранам.
    try { analyticsEvent('screen_view', match.name); } catch {}
}

// Экран с таймерами и подписками кладёт их уборку в `el.dispose` —
// роутер зовёт её, когда снимает экран.
function dispose(el) {
    try { el?.dispose?.(); } catch (e) { console.error('screen dispose failed', e); }
}

function updateBackButton() {
    // На корневых экранах нативную кнопку прячем, на остальных
    // показываем. В VK/браузере platform.backButton — no-op: там роль
    // «назад» играет стрелка в topBar экрана.
    const path = parseHash().path;
    const root = tabs ? !tabs.canGoBack() : (path === '/' || path === '/schedule' || path === '/groups');
    if (root) {
        backButton.hide();
    } else {
        backButton.show();
    }
}

export function initRouter() {
    window.addEventListener('popstate', () => {
        // «Назад» браузера/VK снял ловушку — это наш «назад». Запись без
        // пометки base — переход по ссылке или ручная правка, его разберёт hashchange.
        if (!tabs || !trapArmed || !history.state?.base) return;
        trapArmed = false;
        back();
    });
    window.addEventListener('hashchange', () => {
        if (tabs) {
            if (location.hash === ownHash) return;
            // Адрес поменяли снаружи (ручная правка, ссылка) — это переход.
            // Новая запись истории стала основой: ловушку ставим заново поверх неё.
            trapArmed = false;
            navigate(location.hash);
            return;
        }
        renderCurrent();
    });
    backButton.onClick(back);
    // После перезагрузки страница может открыться прямо на ловушке.
    trapArmed = !!history.state?.trap;
    if (tabs) show(tabs.current()); else renderCurrent();
}
