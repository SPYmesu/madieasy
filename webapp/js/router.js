/**
 * Hash-based router with a Compose-style transition stack. Routes mirror
 * the mobile app's NavRoutes.kt — see `webapp/README.md` for parity rules.
 *
 *   #/                       ← initial (Schedule or GroupSelection chosen at runtime)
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
 *   #/settings/zaoch
 *   #/settings/privacy
 */

import { event as analyticsEvent } from './analytics.js';

const screens = new Map(); // pattern -> render(params) -> Promise<HTMLElement>
const before  = []; // (route) -> void | Promise<void>

export function registerScreen(pattern, render) {
    screens.set(pattern, render);
}

export function onBeforeRoute(fn) {
    before.push(fn);
}

export function navigate(hash) {
    if (!hash.startsWith('#')) hash = '#' + hash;
    if (location.hash === hash) {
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
    // Telegram WebApp dumps its own params (tgWebAppData=…&tgWebAppVersion=…&
    // tgWebAppThemeParams=…) into the URL fragment without a leading slash.
    // They're SDK-internal — Telegram.WebApp.initDataUnsafe exposes the same
    // data — so we ignore the fragment entirely when it doesn't look like
    // one of our routes.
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
        // Patterns may include "{id}" placeholders.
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

async function renderCurrent() {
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
    window.__push?.('render ok, mounting');
    if (currentEl) {
        currentEl.classList.add('screen-exit');
        next.classList.add('screen-enter');
        root.appendChild(next);
        requestAnimationFrame(() => next.classList.remove('screen-enter'));
        const prev = currentEl;
        setTimeout(() => { try { prev.remove(); } catch {} }, 320);
    } else {
        root.innerHTML = '';
        root.appendChild(next);
    }
    currentEl = next;
    updateBackButton();
    // Mirrors mobile TrackScreenView — one event per route navigation, so
    // the Grafana panel can count opens per screen.
    try { analyticsEvent('screen_view', '#' + route.path); } catch {}
}

function backButtonAvailable() {
    // BackButton was added in Bot API 6.1.
    const tg = window.Telegram?.WebApp;
    if (!tg?.BackButton) return false;
    if (typeof tg.isVersionAtLeast === 'function' && !tg.isVersionAtLeast('6.1')) return false;
    return true;
}

function updateBackButton() {
    if (!backButtonAvailable()) return;
    const tg = window.Telegram.WebApp;
    const path = parseHash().path;
    if (path === '/' || path === '/schedule' || path === '/groups') {
        tg.BackButton.hide();
    } else {
        tg.BackButton.show();
    }
}

export function initRouter() {
    window.addEventListener('hashchange', renderCurrent);
    if (backButtonAvailable()) {
        window.Telegram.WebApp.BackButton.onClick(() => history.back());
    }
    renderCurrent();
}
