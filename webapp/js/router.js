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
 *   #/settings/room
 *   #/settings/privacy
 *   #/news
 *   #/news/{slug}
 */

import { event as analyticsEvent } from './analytics.js';
import { backButton } from './platform.js';

const screens = new Map(); // pattern -> render(params) -> Promise<HTMLElement>
const before  = []; // массив хуков (route) -> void | Promise<void>, дёргаются перед рендером

export function registerScreen(pattern, render) {
    screens.set(pattern, render);
}

export function onBeforeRoute(fn) {
    before.push(fn);
}

export function navigate(hash, { replace = false } = {}) {
    if (!hash.startsWith('#')) hash = '#' + hash;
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
    history.back();
}

function parseHash() {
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
    for (const [pattern, render] of screens.entries()) {
        // В паттернах допустимы плейсхолдеры вида "{id}".
        const placeholders = [];
        const re = '^' + pattern.replace(/\{(\w+)\}/g, (_, name) => {
            placeholders.push(name);
            return '([^/]+)';
        }) + '$';
        const m = path.match(new RegExp(re));
        if (m) {
            const out = { ...params };
            placeholders.forEach((name, idx) => { out[name] = decodeURIComponent(m[idx + 1]); });
            return { render, params: out, pattern };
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
        return;
    }
    window.__push?.('render ok, mounting');
    if (currentEl) {
        currentEl.classList.add('screen-exit');
        next.classList.add('screen-enter');
        root.appendChild(next);
        requestAnimationFrame(() => next.classList.remove('screen-enter'));
        const prev = currentEl;
        setTimeout(() => { try { prev.remove(); } catch {} }, 320);
    } else {
        root.replaceChildren(next);
    }
    currentEl = next;
    updateBackButton();
    // Зеркалит мобильный TrackScreenView — одно событие на каждую
    // навигацию, чтобы панель «Использование разделов» в Grafana
    // могла считать открытия по экранам. Имена используем те же
    // самые, что и в composeApp/.../TrackScreenView("X") — иначе
    // bargauge разделит `#/schedule` и `Schedule` на две колонки.
    try { analyticsEvent('screen_view', canonicalScreenName(route.path)); } catch {}
}

// Превращает hash-path в каноничное имя экрана — то же самое, что
// мобилка передаёт в TrackScreenView. Обязательно держать в синхроне
// с composeApp/.../ui/**/TrackScreenView("X").
function canonicalScreenName(path) {
    if (path === '/' || path === '/schedule') return 'Schedule';
    if (path === '/groups') return 'GroupSelection';
    if (path === '/settings') return 'Settings';
    if (path === '/settings/appearance') return 'Appearance';
    if (path === '/settings/appearance/editor') return 'AppearanceEditor';
    if (path === '/settings/calendar') return 'Calendar';
    if (path === '/settings/calendar/setup') return 'CalendarSetup';
    if (path === '/settings/curriculum') return 'Curriculum';
    if (path === '/settings/curriculum/setup') return 'CurriculumSetup';
    if (path === '/settings/exams') return 'ExamSchedule';
    if (path === '/settings/teacher-search') return 'TeacherSearch';
    if (/^\/settings\/teacher\/[^/]+$/.test(path)) return 'TeacherSchedule';
    if (path === '/settings/compare') return 'Compare';
    if (path === '/settings/room') return 'RoomSearch';
    if (path === '/settings/privacy') return 'PrivacyPolicy';
    if (path === '/news') return 'News';
    if (/^\/news\/[^/]+$/.test(path)) return 'NewsArticle';
    if (path === '/nav') return 'Navigation';
    return path; // неизвестный роут отдаём как есть — в дашборде увидим и разберёмся
}

function updateBackButton() {
    // На корневых экранах нативную кнопку прячем, на остальных
    // показываем. В VK/браузере platform.backButton — no-op: там роль
    // «назад» играет стрелка в topBar экрана.
    const path = parseHash().path;
    if (path === '/' || path === '/schedule' || path === '/groups') {
        backButton.hide();
    } else {
        backButton.show();
    }
}

export function initRouter() {
    window.addEventListener('hashchange', renderCurrent);
    backButton.onClick(() => history.back());
    renderCurrent();
}
