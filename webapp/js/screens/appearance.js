import { el, topBar, scaffold, button } from '../components.js';
import { t, setLanguage } from '../i18n.js';
import { back, navigate } from '../router.js';
import { appState } from '../main.js';
import { icons } from '../icons.js';
import { loadTheme } from '../theme.js';

const THEME_MODES = [
    { id: 'SYSTEM', labelKey: 'themeSystem' },
    { id: 'LIGHT',  labelKey: 'themeLight' },
    { id: 'DARK',   labelKey: 'themeDark' },
    { id: 'CUSTOM', labelKey: 'themeCustom' },
];

const LANGUAGES = [
    { code: 'ru', labelKey: 'languageRu' },
    { code: 'en', labelKey: 'languageEn' },
    { code: 'ar', labelKey: 'languageAr' },
    { code: 'fr', labelKey: 'languageFr' },
];

export async function renderAppearance() {
    const sectionTitle = (text) => el('div.section-title', null, text);

    function pickerRow(label, selected, onPick) {
        return el(`div.card.clickable.picker-row${selected ? '.selected' : ''}`, {
            onClick: onPick,
        },
            el('div.picker-label', null, label),
            selected ? el('div.picker-check', null, icons.check()) : null,
        );
    }

    function rerender() {
        // Заголовки тоже переписываем: язык меняется прямо на этом экране,
        // и созданные один раз подписи оставались на прежнем.
        themeTitle.textContent = t('themeSection');
        langTitle.textContent = t('languageSection');
        const barTitle = bar?.querySelector('.topbar-title-main');
        if (barTitle) barTitle.textContent = t('appearanceMenu');
        themeSection.replaceChildren();
        langSection.replaceChildren();
        const cur = appState.settings.get();
        for (const m of THEME_MODES) {
            themeSection.appendChild(
                pickerRow(t(m.labelKey), cur.themeMode === m.id, () => {
                    appState.settings.update(s => ({ ...s, themeMode: m.id }));
                    rerender();
                }),
            );
        }
        if (cur.themeMode === 'CUSTOM') {
            themeSection.appendChild(
                el('div.card.clickable', { onClick: () => navigate('#/settings/appearance/editor') },
                    el('div.settings-row-title', null, t('customizeColors')),
                ),
            );
        }
        for (const l of LANGUAGES) {
            langSection.appendChild(
                pickerRow(t(l.labelKey), cur.language === l.code, () => {
                    appState.settings.update(s => ({ ...s, language: l.code }));
                    setLanguage(l.code);
                    rerender();
                }),
            );
        }
    }

    const themeSection = el('div');
    const langSection = el('div');
    const themeTitle = sectionTitle(t('themeSection'));
    const langTitle = sectionTitle(t('languageSection'));
    const bar = topBar({ title: t('appearanceMenu'), onBack: back });
    rerender();

    return scaffold({
        topBar: bar,
        children: [themeTitle, themeSection, langTitle, langSection],
    });
}

/**
 * «onSurfaceVariant» → «On Surface Variant»: подписи цветов те же, что в
 * мобильном редакторе темы, только выводятся из имени ключа, а не
 * перечисляются вторым списком.
 */
const colorLabel = (key) => key.replace(/([A-Z])/g, ' $1').replace(/^./, (c) => c.toUpperCase());

const COLOR_GROUPS = [
    { titleKey: 'colorGroupMain',      keys: ['primary', 'onPrimary', 'primaryContainer', 'onPrimaryContainer'] },
    { titleKey: 'colorGroupSecondary', keys: ['secondary', 'onSecondary', 'secondaryContainer', 'onSecondaryContainer'] },
    { titleKey: 'colorGroupTertiary',  keys: ['tertiary', 'onTertiary', 'tertiaryContainer', 'onTertiaryContainer'] },
    { titleKey: 'colorGroupError',     keys: ['error', 'onError'] },
    { titleKey: 'colorGroupSurface',   keys: ['background', 'onBackground', 'surface', 'onSurface', 'surfaceVariant', 'onSurfaceVariant'] },
    { titleKey: 'colorGroupOutline',   keys: ['outline', 'outlineVariant'] },
];

export async function renderThemeEditor() {
    // Дефолтную тёмную палитру берём из theme.json — того же, что собран
    // из DefaultThemeColors.Dark. Своя копия здесь тихо расходилась с ней
    // при каждой правке палитры в Kotlin.
    const defaultDark = (await loadTheme())?.dark || {};
    // Рабочую палитру берём из customColors, если она есть, иначе —
    // дефолтную тёмную тему.
    let palette = appState.customColors.get() || { ...defaultDark };

    function commit() {
        appState.customColors.set({ ...palette });
    }

    function openColorPicker(key) {
        // Ключа может не быть, если палитра сохранена версией, где цвета
        // было меньше: берём дефолт этого цвета, а не общий синий.
        showColorPickerDialog(colorLabel(key), palette[key] || defaultDark[key], (newColor) => {
            palette[key] = newColor;
            commit();
            rerender();
        });
    }

    const body = el('div');

    function rerender() {
        body.replaceChildren();
        for (const group of COLOR_GROUPS) {
            body.appendChild(el('div.section-title', null, t(group.titleKey)));
            for (const key of group.keys) {
                body.appendChild(
                    el('div.card.clickable.color-row', { onClick: () => openColorPicker(key) },
                        el('div.color-swatch', { style: { background: palette[key] } }),
                        el('div.color-row-label', null, colorLabel(key)),
                        el('div.color-row-value', null, palette[key]),
                    ),
                );
            }
        }
    }
    rerender();

    const resetBtn = el('button.icon-btn', {
        onClick: () => {
            palette = { ...defaultDark };
            appState.customColors.set(null);
            rerender();
        },
        'aria-label': t('resetColors'),
    }, icons.refresh());

    return scaffold({
        topBar: topBar({
            title: t('themeEditorTitle'),
            onBack: back,
            actions: [resetBtn],
        }),
        children: [body],
    });
}

function showColorPickerDialog(title, initial, onApply) {
    let { r, g, b } = hexToRgb(initial) || { r: 91, g: 155, b: 213 };
    let hex = rgbToHex(r, g, b);

    const scrim = el('div.bottom-sheet-scrim', { onClick: (e) => { if (e.target === scrim) close(); } });
    const sheet = el('div.bottom-sheet.color-picker');
    const swatch = el('div.color-preview', { style: { background: hex } });
    const hexInput = el('input.text-field.hex-input', { value: hex.toUpperCase(), maxlength: 7 });
    const sliderRow = (label, value, onChange) => {
        const sl = el('input', { type: 'range', min: 0, max: 255, value, onInput: (e) => onChange(parseInt(e.target.value, 10)) });
        return el('div.slider-row', null,
            el('span', null, label),
            sl,
            el('span.slider-value', null, value),
        );
    };
    let rSlider, gSlider, bSlider;
    function refreshUi() {
        hex = rgbToHex(r, g, b);
        swatch.style.background = hex;
        hexInput.value = hex.toUpperCase();
        if (rSlider) {
            rSlider.children[1].value = r; rSlider.children[2].textContent = r;
            gSlider.children[1].value = g; gSlider.children[2].textContent = g;
            bSlider.children[1].value = b; bSlider.children[2].textContent = b;
        }
    }

    hexInput.addEventListener('input', () => {
        const parsed = hexToRgb(hexInput.value);
        if (parsed) { r = parsed.r; g = parsed.g; b = parsed.b; refreshUi(); }
    });

    rSlider = sliderRow('R', r, (v) => { r = v; refreshUi(); });
    gSlider = sliderRow('G', g, (v) => { g = v; refreshUi(); });
    bSlider = sliderRow('B', b, (v) => { b = v; refreshUi(); });

    sheet.appendChild(el('div.bottom-sheet-handle'));
    // Заголовок с именем цвета — иначе непонятно, какой из двух десятков
    // сейчас правится: в мобильном диалоге он есть.
    sheet.appendChild(el('div.note-dialog-title', null, title));
    sheet.appendChild(swatch);
    sheet.appendChild(hexInput);
    sheet.appendChild(rSlider);
    sheet.appendChild(gSlider);
    sheet.appendChild(bSlider);
    sheet.appendChild(
        el('div.color-picker-actions', null,
            el('button.btn.btn-text', { onClick: () => close() }, t('colorCancel')),
            el('button.btn.btn-primary', { onClick: () => { onApply(hex); close(); } }, t('colorApply')),
        ),
    );
    scrim.appendChild(sheet);
    document.body.appendChild(scrim);
    function close() { scrim.remove(); }
}

function hexToRgb(h) {
    if (!h) return null;
    const m = h.replace('#', '').match(/^([\dA-Fa-f]{6})$/);
    if (!m) return null;
    const n = parseInt(m[1], 16);
    return { r: (n >> 16) & 0xFF, g: (n >> 8) & 0xFF, b: n & 0xFF };
}
function rgbToHex(r, g, b) {
    return '#' + [r, g, b].map(x => x.toString(16).padStart(2, '0')).join('');
}
