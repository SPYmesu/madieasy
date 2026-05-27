/**
 * Bootstrap entry. Owns global state (app settings, selected group),
 * wires routing, and registers screens.
 */
import { applyTheme } from './theme.js';
import { initI18n, setLanguage, getLanguage } from './i18n.js';
import { store } from './cache.js';
import { atom } from './state.js';
import { initRouter, navigate, registerScreen } from './router.js';
import { initAnalytics } from './analytics.js';

import { renderGroupSelection } from './screens/group-selection.js';
import { renderSchedule }        from './screens/schedule.js';
import { renderSettings }        from './screens/settings.js';
import { renderAppearance, renderThemeEditor } from './screens/appearance.js';
import { renderExamSchedule }    from './screens/exams.js';
import { renderTeacherSearch, renderTeacherSchedule } from './screens/teachers.js';
import { renderCalendar, renderCalendarSetup } from './screens/calendar.js';
import { renderCurriculum, renderCurriculumSetup } from './screens/curriculum.js';
import { renderCompare }         from './screens/compare.js';
import { renderRoomSearch }      from './screens/room-search.js';
import { renderZaoch }           from './screens/zaoch.js';
import { renderPrivacy }         from './screens/privacy.js';

// ---- Global app state ----
export const appState = {
    settings:        atom({ themeMode: 'DARK', language: 'ru' }),
    customColors:    atom(null),
    selectedGroup:   atom(null),
};

const STORE_KEYS = {
    settings: 'app.settings',
    customColors: 'app.customColors',
    selectedGroup: 'app.selectedGroup',
};

async function bootSettings() {
    const s = await store.getJson(STORE_KEYS.settings, null);
    if (s) appState.settings.set(s);

    const cc = await store.getJson(STORE_KEYS.customColors, null);
    if (cc) appState.customColors.set(cc);

    const sg = await store.getJson(STORE_KEYS.selectedGroup, null);
    if (sg) appState.selectedGroup.set(sg);

    // Persist on change
    appState.settings.subscribe(v => store.setJson(STORE_KEYS.settings, v));
    appState.customColors.subscribe(v => {
        if (v) store.setJson(STORE_KEYS.customColors, v);
        else   store.remove(STORE_KEYS.customColors);
    });
    appState.selectedGroup.subscribe(v => {
        if (v) store.setJson(STORE_KEYS.selectedGroup, v);
        else   store.remove(STORE_KEYS.selectedGroup);
    });
}

async function applySettingsToUi() {
    const { themeMode, language } = appState.settings.get();
    const customColors = appState.customColors.get();
    const palette = themeMode === 'CUSTOM' && customColors ? customColors
                   : themeMode === 'LIGHT' ? 'light'
                   : themeMode === 'SYSTEM' ? (matchMedia('(prefers-color-scheme: dark)').matches ? 'dark' : 'light')
                   : 'dark';
    await applyTheme(palette);
    setLanguage(language);
}

function registerScreens() {
    registerScreen('/',                     async () => decideRoot());
    registerScreen('/groups',               renderGroupSelection);
    registerScreen('/schedule',             renderSchedule);
    registerScreen('/settings',             renderSettings);
    registerScreen('/settings/appearance',  renderAppearance);
    registerScreen('/settings/appearance/editor', renderThemeEditor);
    registerScreen('/settings/exams',       renderExamSchedule);
    registerScreen('/settings/teacher-search', renderTeacherSearch);
    registerScreen('/settings/teacher/{id}', renderTeacherSchedule);
    registerScreen('/settings/calendar',    renderCalendar);
    registerScreen('/settings/calendar/setup', renderCalendarSetup);
    registerScreen('/settings/curriculum',  renderCurriculum);
    registerScreen('/settings/curriculum/setup', renderCurriculumSetup);
    registerScreen('/settings/compare',     renderCompare);
    registerScreen('/settings/room',        renderRoomSearch);
    registerScreen('/settings/zaoch',       renderZaoch);
    registerScreen('/settings/privacy',     renderPrivacy);
}

async function decideRoot() {
    const sg = appState.selectedGroup.get();
    if (sg) navigate('#/schedule');
    else    navigate('#/groups');
    // Return a placeholder while we redirect; the router will replace it.
    const el = document.createElement('section');
    el.className = 'screen';
    el.innerHTML = '<div class="empty-state"><div class="spinner"></div></div>';
    return el;
}

// ---- In-page debug overlay (Telegram WebApp has no DevTools on most clients) ----
// Piggybacks on window.__push set up by the inline probe in index.html — that
// one is guaranteed to be running even if anything below blows up.
const dbg = {
    step(msg)  { (window.__push || console.log)('· ' + msg); },
    error(msg) { (window.__push || console.error)('!! ' + msg); },
    clear()    { /* no-op — leave the log visible */ },
};
dbg.step('main.js: top-level reached');

async function withTimeout(label, ms, p) {
    return await Promise.race([
        p,
        new Promise((_, rej) => setTimeout(() => rej(new Error(`${label} timeout after ${ms}ms`)), ms)),
    ]);
}

async function main() {
    // Signal to the inline probe in index.html that the ES-module bootstrap ran.
    try { window.__bootReady = true; } catch {}
    dbg.step('starting…');
    const tg = window.Telegram?.WebApp;
    const tgInfo = tg ? `tg=${tg.version || '?'} platform=${tg.platform || '?'}` : 'tg=NOT IN TELEGRAM';

    try { tg?.ready(); } catch (e) { dbg.error('tg.ready: ' + e); throw e; }
    try { tg?.expand(); } catch (e) { /* non-fatal */ }

    dbg.step(`${tgInfo} — bootSettings…`);
    await withTimeout('bootSettings', 8000, bootSettings());

    // Wire telemetry as early as possible so any errors during the rest of
    // the bootstrap (i18n fetch fail, theme.json broken, …) get captured.
    // Version comes from /assets/generated/version.json — best-effort.
    let appVersion, buildNumber;
    try {
        const v = await fetch('/assets/generated/version.json').then(r => r.json());
        appVersion = v?.versionName;
        buildNumber = v?.buildNumber;
    } catch {}
    initAnalytics({ appVersion, buildNumber }).catch(() => {});

    dbg.step(`${tgInfo} — i18n…`);
    await withTimeout('initI18n', 8000, initI18n(appState.settings.get().language || 'ru'));

    dbg.step(`${tgInfo} — theme…`);
    await withTimeout('applySettingsToUi', 8000, applySettingsToUi());

    appState.settings.subscribe(applySettingsToUi);
    appState.customColors.subscribe(applySettingsToUi);

    const urlParams = new URLSearchParams(location.search);
    const groupId = parseInt(urlParams.get('group'), 10);
    const groupName = urlParams.get('name');
    if (Number.isFinite(groupId) && groupName) {
        appState.selectedGroup.set({ id: groupId, name: decodeURIComponent(groupName) });
    }

    const startParam = tg?.initDataUnsafe?.start_param;
    if (startParam && startParam.startsWith('group-')) {
        const id = parseInt(startParam.slice('group-'.length), 10);
        if (Number.isFinite(id) && !appState.selectedGroup.get()) {
            appState.selectedGroup.set({ id, name: '#' + id });
        }
    }

    dbg.step(`${tgInfo} — routing…`);
    registerScreens();
    initRouter();
    dbg.clear();
}

main().catch((err) => {
    dbg.error('bootstrap: ' + (err?.stack || err?.message || err));
});
