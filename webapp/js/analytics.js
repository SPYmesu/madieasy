/**
 * WebApp-side telemetry shim — mirrors the mobile AnalyticsClient but in
 * vanilla JS. Pushes batched events/errors to `/api/_events` on the same
 * origin so the server can fold them into the `app_errors_total` /
 * `app_events_total` metrics + Loki logs.
 *
 * Same hardening rules as the mobile client:
 *   - in-memory queue, bounded at 100
 *   - flush every 30 s OR at 50-event threshold OR explicit flush()
 *   - network failure drops the batch (no retry, no localStorage replay)
 *   - opt-out flushes the queue immediately
 *
 * Anonymous identity:
 *   - prefer a SHA-256 hash of `tg.initDataUnsafe.user.id` (truncated to 16
 *     hex chars) — same value across reinstalls, but cannot be reversed to
 *     the actual Telegram user id.
 *   - fall back to a CloudStorage UUID when initData is unavailable
 *     (browser / outside Telegram).
 */

import { store } from './cache.js';

const ENDPOINT = '/api/_events';
const MAX_QUEUE = 100;
const FLUSH_THRESHOLD = 50;
const FLUSH_INTERVAL_MS = 30_000;
const MAX_BATCH = 50;
const STORE_OPT_OUT  = 'app.analytics.optOut';
const STORE_ANON_ID  = 'app.analytics.anonId';

let _enabled = true;
let _anonymousId = 'webapp-bootstrap';
let _appVersion = '0.7.3-BETA';
let _buildNumber = 'unknown';
const _platform = `TgWeb ${navigator.userAgent.slice(0, 60)}`;
const _queue = [];

let _flushTimer = null;
let _initialised = false;

async function hashHex(input) {
    // SubtleCrypto fallbacks: not all WebViews expose it (older Telegram on
    // Android < 7 was missing it). When absent, return a non-cryptographic
    // but stable djb2-like hash — anonymity is preserved either way.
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
    // Pseudo-random fallback. Acceptable for our purposes — collisions don't
    // matter since the value is anonymous anyway.
    return 'xxxxxxxx-xxxx-4xxx-yxxx-xxxxxxxxxxxx'.replace(/[xy]/g, c => {
        const r = (Math.random() * 16) | 0;
        const v = c === 'x' ? r : (r & 0x3) | 0x8;
        return v.toString(16);
    });
}

async function resolveAnonymousId() {
    const tgUser = window.Telegram?.WebApp?.initDataUnsafe?.user?.id;
    if (tgUser) return 'tg-' + (await hashHex('madieasy:' + tgUser));
    const existing = await store.getJson(STORE_ANON_ID, null);
    if (existing) return existing;
    const fresh = 'web-' + uuid4();
    await store.setJson(STORE_ANON_ID, fresh);
    return fresh;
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
    if (_queue.length >= MAX_QUEUE) _queue.shift();   // drop oldest
    _queue.push(record);
    if (_queue.length >= FLUSH_THRESHOLD) flush();
}

export async function flush() {
    if (_queue.length === 0) return;
    const batch = _queue.splice(0, MAX_BATCH);
    try {
        await fetch(ENDPOINT, {
            method: 'POST',
            headers: { 'Content-Type': 'application/json' },
            body: JSON.stringify(batch),
            // sendBeacon-style: don't pin the spinner waiting for the response.
            keepalive: true,
        });
    } catch {
        // Network drop. Don't re-queue — would risk an infinite-loop on hard
        // outage. Telemetry is best-effort.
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

export function error(err, screen, extra) {
    const e = err instanceof Error ? err : new Error(String(err));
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

// Mirror the server-side whitelist — anything not in this set is dropped.
const EXTRA_WHITELIST = new Set([
    'groupId', 'groupName', 'teacherId', 'source', 'count', 'lang',
    'screen', 'from', 'to', 'weekType',
]);

function filterExtra(extra) {
    if (!extra || typeof extra !== 'object') return undefined;
    const out = {};
    for (const k of Object.keys(extra)) {
        if (EXTRA_WHITELIST.has(k)) out[k] = extra[k];
    }
    return Object.keys(out).length ? out : undefined;
}

/**
 * Wire up window.onerror + unhandledrejection. Idempotent.
 * Reads opt-out preference + app version, then starts the queue.
 */
export async function initAnalytics({ appVersion, buildNumber } = {}) {
    if (_initialised) return;
    _initialised = true;

    if (appVersion)  _appVersion  = appVersion;
    if (buildNumber) _buildNumber = buildNumber;

    const optOut = await store.getJson(STORE_OPT_OUT, false);
    _enabled = !optOut;

    _anonymousId = await resolveAnonymousId();

    window.addEventListener('error', (evt) => {
        if (!_enabled) return;
        const err = evt.error || new Error(evt.message || 'unknown error');
        error(err, /*screen*/ document.location.hash || '/', {
            source: 'window.error',
        });
    });
    window.addEventListener('unhandledrejection', (evt) => {
        if (!_enabled) return;
        const reason = evt.reason;
        const err = reason instanceof Error
            ? reason
            : new Error(typeof reason === 'string' ? reason : JSON.stringify(reason));
        error(err, /*screen*/ document.location.hash || '/', {
            source: 'unhandledrejection',
        });
    });

    // Flush right before the WebApp tears down so the last batch isn't lost.
    window.addEventListener('pagehide', () => { flush(); });
    // Telegram's BackButton can hide the page without firing pagehide on all
    // clients — `visibilitychange` is the more reliable cross-platform hook.
    document.addEventListener('visibilitychange', () => {
        if (document.visibilityState === 'hidden') flush();
    });

    if (_enabled) scheduleFlushTimer();
    if (_enabled) reportStartup();
}

/**
 * Single-shot `app_started` event with theme/lang/network/cloudstorage
 * usage. Mirrors mobile App.kt LaunchedEffect — gives "App usage"
 * dashboard a per-WebApp-session row.
 */
async function reportStartup() {
    try {
        const tg = window.Telegram?.WebApp;
        // `tg.initData` is non-empty only when launched from inside Telegram —
        // a plain browser pointing at madieasy.spyme.su has the SDK script
        // but no real init data, so this distinguishes those two flows.
        const insideTg = !!(tg && tg.initData && tg.initData.length > 0);
        const tgPlatform = tg?.platform || '';
        const source = insideTg ? `tg-${tgPlatform || 'unknown'}` : 'direct';
        const usage = await store.cloudUsage().catch(() => null);
        const coldStartMs = Math.round(performance.now());
        // Same store key main.js writes the selected group to; we read it
        // here so app_started carries the user's current group — that's what
        // the Product → "Топ-15 групп" panel filters on (`name="app_started"`
        // to exclude inline bot picks and one-shot group_selected events).
        const sg = await store.getJson('app.selectedGroup', null).catch(() => null);
        event('app_started', '#/', {
            source,
            count: coldStartMs,
            ...(sg && Number.isFinite(sg.id) ? { groupId: sg.id, groupName: sg.name } : {}),
        });
        // CloudStorage size deserves its own event so it's queryable
        // independently. Telegram per-key limit is 4 KB and per-user
        // ~1024 keys, so anything > 80% of either deserves attention.
        if (usage) {
            event('cloudstorage_size', '#/', {
                count: usage.bytes,
                source: 'tg',
            });
        }
    } catch {}
}

export async function setShareAnalytics(enabled) {
    store.setJson(STORE_OPT_OUT, !enabled);
    if (enabled) {
        _enabled = true;
        scheduleFlushTimer();
        event('share_analytics_changed', '#/settings', { enabled: true });
        await flush();
    } else {
        event('share_analytics_changed', '#/settings', { enabled: false });
        await flush();
        _enabled = false;
        clearFlushTimer();
        _queue.length = 0;
    }
}

export function isShareAnalyticsEnabled() {
    return _enabled;
}
