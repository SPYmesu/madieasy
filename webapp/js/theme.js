/**
 * Подгрузка темы. Читает /assets/generated/theme.json (его собирает
 * server/.../GenerateWebappAssets.kt) и накатывает выбранную палитру
 * на CSS-переменные.
 */
let themeCache = null;

const CSS_VAR_MAP = {
    primary: '--md-primary',
    onPrimary: '--md-on-primary',
    primaryContainer: '--md-primary-container',
    onPrimaryContainer: '--md-on-primary-container',
    secondary: '--md-secondary',
    onSecondary: '--md-on-secondary',
    secondaryContainer: '--md-secondary-container',
    onSecondaryContainer: '--md-on-secondary-container',
    tertiary: '--md-tertiary',
    onTertiary: '--md-on-tertiary',
    tertiaryContainer: '--md-tertiary-container',
    onTertiaryContainer: '--md-on-tertiary-container',
    error: '--md-error',
    onError: '--md-on-error',
    background: '--md-background',
    onBackground: '--md-on-background',
    surface: '--md-surface',
    onSurface: '--md-on-surface',
    surfaceVariant: '--md-surface-variant',
    onSurfaceVariant: '--md-on-surface-variant',
    outline: '--md-outline',
    outlineVariant: '--md-outline-variant',
};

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
    for (const [key, cssVar] of Object.entries(CSS_VAR_MAP)) {
        if (palette[key]) root.style.setProperty(cssVar, palette[key]);
    }
}
