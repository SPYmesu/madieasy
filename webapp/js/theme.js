/**
 * Подгрузка темы. Читает /assets/generated/theme.json (его собирает
 * server/.../GenerateWebappAssets.kt) и накатывает выбранную палитру
 * на CSS-переменные.
 */
let themeCache = null;

/** Цвета палитры, которые красят страницу: `onPrimary` → `--md-on-primary`. */
const COLOR_KEYS = [
    'primary', 'onPrimary', 'primaryContainer', 'onPrimaryContainer',
    'secondary', 'onSecondary', 'secondaryContainer', 'onSecondaryContainer',
    'tertiary', 'onTertiary', 'tertiaryContainer', 'onTertiaryContainer',
    'error', 'onError', 'background', 'onBackground',
    'surface', 'onSurface', 'surfaceVariant', 'onSurfaceVariant',
    'outline', 'outlineVariant',
];

/** Палитра из адреса страницы: цвета в порядке COLOR_KEYS, hex без «#» через «-». */
export function paletteFromParam(raw) {
    const parts = (raw || '').split('-');
    if (parts.length !== COLOR_KEYS.length || !parts.every(p => /^[0-9a-f]{6}$/i.test(p))) return null;
    return Object.fromEntries(COLOR_KEYS.map((key, i) => [key, '#' + parts[i]]));
}

export async function loadTheme() {
    if (themeCache) return themeCache;
    try {
        const res = await fetch('/assets/generated/theme.json', { cache: 'no-cache' });
        if (!res.ok) throw new Error(`HTTP ${res.status}`);
        themeCache = await res.json();
        return themeCache;
    } catch (err) {
        console.warn('theme.json not available, using fallback', err);
        themeCache = null;
        return null;
    }
}

// Номер последнего вызова applyTheme: вызов, который ждал theme.json,
// не должен перекрасить страницу поверх палитры, применённой после него.
let applySeq = 0;

export async function applyTheme(mode /* 'light' | 'dark' | { ...custom palette } */) {
    const seq = ++applySeq;
    let palette;
    if (typeof mode === 'object' && mode) {
        palette = mode;
    } else {
        const theme = await loadTheme();
        if (!theme || seq !== applySeq) return;
        palette = theme[mode === 'light' ? 'light' : 'dark'];
    }
    if (!palette) return;
    const root = document.documentElement;
    for (const key of COLOR_KEYS) {
        if (palette[key]) root.style.setProperty('--md-' + key.replace(/[A-Z]/g, c => '-' + c.toLowerCase()), palette[key]);
    }
}
