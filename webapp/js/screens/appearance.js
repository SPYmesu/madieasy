import { el, topBar, scaffold, iconButton, openSheet, copyText } from '../components.js';
import { t, setLanguage, currentStrings } from '../i18n.js';
import { back, navigate } from '../router.js';
import { appState } from '../main.js';
import { icons } from '../icons.js';
import { loadTheme } from '../theme.js';
import { setVerticalSwipes } from '../platform.js';
import { appVersionName } from '../analytics.js';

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
    { code: 'pt', labelKey: 'languagePt' },
];

const presetName = (id) => currentStrings()?.themePresetNames?.[id] || id;

const samePalette = (a, b) => !!a && !!b && Object.keys(b).every(k => a[k] === b[k]);

/** Превью палитры: её фон, кружки трёх акцентов, подпись. */
function presetCard(p, name, selected, onClick, open = false) {
    const c = p.colors;
    const highlighted = selected || open;
    return el(`div.preset-card${highlighted ? '.selected' : ''}`, {
        style: { background: c.background, color: c.onBackground, borderColor: highlighted ? '' : c.outlineVariant },
        onClick,
    },
        el('div.preset-dots', null,
            ...[c.primary, c.secondary, c.tertiary].map(col => el('span.preset-dot', { style: { background: col } })),
            selected ? el('span.preset-check', { style: { color: c.primary } }, icons.check()) : null,
        ),
        el('div.preset-name', null, name),
    );
}

export async function renderAppearance() {
    const presets = (await loadTheme())?.presets || [];

    // Синие заголовки секций — как SectionTitle в приложении.
    const sectionTitle = (text) => el('div.section-title.settings-section-title', null, text);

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
        const active = cur.themeMode === 'CUSTOM'
            ? presets.find(p => samePalette(appState.customColors.get(), p.colors)) : null;
        for (const m of THEME_MODES) {
            // Готовая тема хранится как «Своя», но студент ничего своего не
            // делал — отметка стоит на готовой теме ниже, а не здесь.
            const selected = cur.themeMode === m.id && !(m.id === 'CUSTOM' && active);
            themeSection.appendChild(
                pickerRow(t(m.labelKey), selected, () => {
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
        presetsTitle.textContent = t('themePresets');
        // Раскрытая тема — та, чья вариация выбрана; смена выбора раскрывает
        // тему заново, тап по другой теме лишь показывает её вариации.
        if (active !== shownActive) {
            shownActive = active;
            openFamily = active?.variant ? active.family : null;
        }
        const apply = (p) => {
            appState.customColors.set({ ...p.colors });
            appState.settings.update(s => ({ ...s, themeMode: 'CUSTOM' }));
            rerender();
        };
        presetGrid.replaceChildren();
        for (const family of [...new Set(presets.map(p => p.family))]) {
            const own = presets.filter(p => p.family === family);
            // Карточка темы показывает выбранную вариацию, иначе первую.
            const shown = own.find(p => p === active) || own[0];
            // AMOLED без вариаций — отдельной строкой во всю ширину, под ним
            // темы по три в ряд; рамка — у раскрытой темы, галочка — у темы,
            // чья вариация выбрана, и у самой вариации внизу.
            const card = presetCard(shown, presetName(family), active?.family === family, () => {
                openFamily = own.length === 1 ? null : family;
                // Тап сразу применяет основной вариант темы и раскрывает
                // остальные: раньше он только раскрывал, и тема не менялась.
                if (active?.family !== family) return apply(own[0]);
                rerender();
            }, openFamily === family);
            if (own.length === 1) card.classList.add('preset-wide');
            presetGrid.appendChild(card);
        }
        variantGrid.replaceChildren();
        variantGrid.hidden = !openFamily;
        for (const p of presets.filter(p => p.family === openFamily)) {
            variantGrid.appendChild(presetCard(p, presetName(p.variant), p === active, () => apply(p)));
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
    const presetsTitle = sectionTitle(t('themePresets'));
    const presetGrid = el('div.preset-grid');
    const variantGrid = el('div.preset-grid.preset-variants');
    let openFamily = null;
    let shownActive;
    const bar = topBar({ title: t('appearanceMenu'), onBack: back });
    rerender();

    return scaffold({
        topBar: bar,
        children: [themeTitle, themeSection, presetsTitle, presetGrid, variantGrid, langTitle, langSection],
    });
}

/** Название и подсказка цвета на языке интерфейса; ключ — как в CustomThemeColors. */
const colorLabel = (key) => currentStrings()?.colorRoleNames?.[key] || key;
const colorHint = (key) => currentStrings()?.colorRoleHints?.[key] || '';

/**
 * Уменьшенный экран расписания в цветах редактируемой палитры: каждая его
 * часть по тапу открывает свой цвет. Текст предметов нарисован полосками —
 * образец не зависит от языка и данных.
 */
function themePreview(c, onPick) {
    const s = currentStrings() || {};
    const part = (sel, key, style, ...children) => el(sel, {
        style,
        onClick: (e) => { e.stopPropagation(); onPick(key); },
    }, ...children);
    const bar = (w, h, key) => part('div.tp-bar', key, null,
        el('div', { style: { width: `${w}px`, height: `${h}px`, borderRadius: `${h / 2}px`, background: c[key] } }));
    const label = (text, key, bgKey, bg) => part('span.tp-label', bgKey || key, bg ? { background: bg } : null,
        part('span', key, { color: c[key] }, text));
    const day = (n, bgKey, fgKey) => part('div.tp-day', bgKey, { background: c[bgKey] },
        part('span', fgKey, { color: c[fgKey] }, n));
    const line = () => part('div.tp-line', 'outlineVariant', null, el('div', { style: { background: c.outlineVariant } }));
    // Фон плашки типа пары — её цвет на 15%, как в расписании.
    const chip = (text, key) => label(text, key, key, `${c[key]}26`);

    return part('div.tp', 'background', { background: c.background },
        part('div.tp-top', 'surface', { background: c.surface },
            el('div.tp-row', null,
                el('div.tp-grow', null, bar(110, 10, 'onSurface'), bar(70, 7, 'onSurfaceVariant')),
                part('div.tp-dot', 'primary', { background: c.primary }),
            ),
            el('div.tp-days', null,
                day('6', 'surfaceVariant', 'onSurfaceVariant'),
                day('7', 'primaryContainer', 'onPrimaryContainer'),
                day('8', 'primary', 'onPrimary'),
                day('9', 'surfaceVariant', 'error'),
            ),
        ),
        el('div.tp-body', null,
            part('div.tp-card', 'primaryContainer', { background: c.primaryContainer },
                label('9:00 – 10:30', 'onPrimaryContainer'),
                bar(150, 9, 'onPrimaryContainer'),
                part('div.tp-progress', 'onPrimaryContainer', { background: `${c.onPrimaryContainer}33` },
                    el('div', { style: { width: '60%', background: c.onPrimaryContainer } })),
            ),
            el('div.tp-row', null, line(), bar(40, 7, 'onSurfaceVariant'), line()),
            part('div.tp-card', 'surfaceVariant', { background: c.surfaceVariant },
                el('div.tp-row', null,
                    label('10:40 – 12:10', 'primary'),
                    el('div.tp-grow'),
                    label('214', 'onSecondaryContainer', 'secondaryContainer', c.secondaryContainer),
                ),
                bar(130, 9, 'onSurface'),
                bar(90, 7, 'onSurfaceVariant'),
                el('div.tp-row', null, chip(s.lecture, 'secondary'), chip(s.practice, 'primary'), chip(s.lab, 'tertiary')),
            ),
        ),
    );
}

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
        body.replaceChildren(
            el('div.tp-hint', null, t('colorPreviewHint')),
            themePreview({ ...defaultDark, ...palette }, openColorPicker),
        );
        for (const group of COLOR_GROUPS) {
            body.appendChild(el('div.section-title', null, t(group.titleKey)));
            for (const key of group.keys) {
                body.appendChild(
                    el('div.card.clickable.color-row', { onClick: () => openColorPicker(key) },
                        el('div.color-swatch', { style: { background: palette[key] } }),
                        el('div.color-row-text', null,
                            el('div.color-row-label', null, colorLabel(key)),
                            el('div.color-row-hint', null, colorHint(key)),
                        ),
                        el('div.color-row-value', null, palette[key]),
                    ),
                );
            }
        }
    }
    rerender();

    function reset() {
        palette = { ...defaultDark };
        appState.customColors.set(null);
        rerender();
    }

    function copyTheme() {
        copyText(themeToText({ ...defaultDark, ...palette }));
        const dialog = el('div.note-dialog');
        const close = openSheet(dialog);
        dialog.append(
            el('div.note-dialog-title', null, t('themeCopied')),
            el('div.export-dialog-text', null, t('themeCopiedHint')),
            el('div.note-dialog-actions', null, el('button.btn.btn-text', { onClick: () => close() }, t('gotIt'))),
        );
    }

    /** Поле для текста темы, присланного сообщением. Зеркалит PasteThemeDialog в приложении. */
    function openPasteDialog() {
        const dialog = el('div.note-dialog');
        const close = openSheet(dialog);
        const textarea = el('textarea.note-textarea', { placeholder: t('themePasteHint'), rows: 5 });
        const error = el('div.settings-row-sub.theme-paste-error');
        const applyBtn = el('button.btn.btn-text', {
            onClick: () => {
                const colors = themeFromText(textarea.value, defaultDark);
                if (!colors) { error.textContent = t('themePasteError'); return; }
                palette = colors;
                commit();
                appState.settings.update(s => ({ ...s, themeMode: 'CUSTOM' }));
                rerender();
                close();
            },
        }, t('apply'));
        applyBtn.disabled = true;
        textarea.addEventListener('input', () => {
            applyBtn.disabled = !textarea.value.trim();
            error.textContent = '';
        });
        dialog.append(
            el('div.note-dialog-title', null, t('themePaste')),
            textarea,
            error,
            el('div.note-dialog-actions', null,
                el('button.btn.btn-text', { onClick: () => close() }, t('colorCancel')),
                applyBtn,
            ),
        );
        queueMicrotask(() => textarea.focus());
    }

    function openMenu() {
        const sheet = el('div.bottom-sheet.lesson-sheet');
        const close = openSheet(sheet);
        const item = (label, action) => el('button.lesson-sheet-action', {
            onClick: () => { close(); action(); },
        }, label);
        sheet.append(
            el('div.bottom-sheet-handle'),
            item(t('themeCopy'), copyTheme),
            item(t('themePaste'), openPasteDialog),
            item(t('resetColors'), reset),
        );
    }

    const menuBtn = iconButton({ label: t('moreActions'), glyph: icons.moreVert(), onClick: openMenu });

    return scaffold({
        topBar: topBar({
            title: t('themeEditorTitle'),
            onBack: back,
            actions: [menuBtn],
        }),
        children: [body],
    });
}

const COLOR_KEYS = COLOR_GROUPS.flatMap(g => g.keys);

/** Тема текстом для пересылки — тот же формат, что ThemeShare.kt в приложении. */
function themeToText(palette) {
    return JSON.stringify({
        app: 'MadiEasy',
        appVersion: appVersionName(),
        colors: Object.fromEntries(COLOR_KEYS.map(k => [k, palette[k].toLowerCase()])),
    });
}

/**
 * Палитра из текста темы или null — по тем же правилам, что ThemeShare.decode:
 * JSON между первой `{` и последней `}`, недостающие цвета из `defaults`.
 */
function themeFromText(text, defaults) {
    const start = text.indexOf('{');
    const end = text.lastIndexOf('}');
    if (start < 0 || end <= start) return null;
    let colors;
    try { colors = JSON.parse(text.slice(start, end + 1)).colors; } catch { return null; }
    if (!colors || typeof colors !== 'object' || Array.isArray(colors)) return null;
    const parsed = {};
    for (const k of COLOR_KEYS) {
        const v = typeof colors[k] === 'string' ? colors[k].trim() : '';
        if (/^#?[\da-f]{6}$/i.test(v)) parsed[k] = '#' + v.replace('#', '').toLowerCase();
    }
    return Object.keys(parsed).length ? { ...defaults, ...parsed } : null;
}

function showColorPickerDialog(title, initial, onApply) {
    let { r, g, b } = hexToRgb(initial) || { r: 91, g: 155, b: 213 };
    // Круг и яркость правят HSV, ползунки и HEX — RGB; держим оба и
    // пересчитываем одно из другого, чтобы у серого не терялся оттенок.
    let [h, s, v] = rgbToHsv(r, g, b);
    let hex = rgbToHex(r, g, b);

    const sheet = el('div.bottom-sheet.color-picker');
    const close = openSheet(sheet, { onClose: () => setVerticalSwipes(true) });
    // Было → стало
    const newSwatch = el('div', { style: { background: hex } });
    const swatch = el('div.color-preview', null, el('div', { style: { background: hex } }), newSwatch);
    const hexInput = el('input.text-field.hex-input', { value: hex.toUpperCase(), maxlength: 7 });
    const sliderRow = (label, value, onChange, cls = '') => {
        const sl = el('input', { type: 'range', min: 0, max: 255, value, onInput: (e) => onChange(parseInt(e.target.value, 10)) });
        return el(`div.slider-row${cls}`, null,
            el('span', null, label),
            sl,
            el('span.slider-value', null, value),
        );
    };

    // Круг оттенков: угол — оттенок (0° справа, по часовой), расстояние
    // от центра — насыщенность; яркость только затемняет круг.
    const wheelShade = el('div.color-wheel-shade');
    const thumb = el('div.color-wheel-thumb');
    const wheel = el('div.color-wheel', null, wheelShade, thumb);
    const pick = (e) => {
        const rect = wheel.getBoundingClientRect();
        const dx = e.clientX - rect.left - rect.width / 2;
        const dy = e.clientY - rect.top - rect.height / 2;
        h = (Math.atan2(dy, dx) * 180 / Math.PI + 360) % 360;
        s = Math.min(1, Math.hypot(dx, dy) / (rect.width / 2));
        fromHsv();
    };
    wheel.addEventListener('pointerdown', (e) => { wheel.setPointerCapture(e.pointerId); pick(e); });
    wheel.addEventListener('pointermove', (e) => { if (wheel.hasPointerCapture(e.pointerId)) pick(e); });

    let rSlider, gSlider, bSlider, vSlider;
    function refreshUi() {
        hex = rgbToHex(r, g, b);
        newSwatch.style.background = hex;
        hexInput.value = hex.toUpperCase();
        const rad = h * Math.PI / 180;
        thumb.style.left = `${50 + Math.cos(rad) * s * 50}%`;
        thumb.style.top = `${50 + Math.sin(rad) * s * 50}%`;
        thumb.style.background = hex;
        wheelShade.style.opacity = 1 - v;
        if (rSlider) {
            rSlider.children[1].value = r; rSlider.children[2].textContent = r;
            gSlider.children[1].value = g; gSlider.children[2].textContent = g;
            bSlider.children[1].value = b; bSlider.children[2].textContent = b;
            const vv = Math.round(v * 255);
            vSlider.children[1].value = vv; vSlider.children[2].textContent = vv;
        }
    }
    function fromHsv() {
        [r, g, b] = hsvToRgb(h, s, v);
        refreshUi();
    }
    function fromRgb() {
        const [hh, ss, vv] = rgbToHsv(r, g, b);
        if (ss > 0) h = hh;
        if (vv > 0) s = ss;
        v = vv;
        refreshUi();
    }

    hexInput.addEventListener('input', () => {
        const parsed = hexToRgb(hexInput.value);
        if (parsed) { r = parsed.r; g = parsed.g; b = parsed.b; fromRgb(); }
    });

    vSlider = sliderRow(t('colorBrightness'), Math.round(v * 255), (x) => { v = x / 255; fromHsv(); }, '.slider-row-wide');
    rSlider = sliderRow('R', r, (x) => { r = x; fromRgb(); });
    gSlider = sliderRow('G', g, (x) => { g = x; fromRgb(); });
    bSlider = sliderRow('B', b, (x) => { b = x; fromRgb(); });
    refreshUi();

    sheet.appendChild(el('div.bottom-sheet-handle'));
    // Заголовок с именем цвета — иначе непонятно, какой из двух десятков
    // сейчас правится: в мобильном диалоге он есть.
    sheet.appendChild(el('div.note-dialog-title', null, title));
    sheet.appendChild(swatch);
    sheet.appendChild(wheel);
    sheet.appendChild(vSlider);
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
    // Вертикальный жест по кругу иначе сворачивает Telegram.
    setVerticalSwipes(false);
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
/** RGB 0..255 → [оттенок 0..360, насыщенность 0..1, яркость 0..1]. */
function rgbToHsv(r, g, b) {
    const [rf, gf, bf] = [r / 255, g / 255, b / 255];
    const max = Math.max(rf, gf, bf);
    const d = max - Math.min(rf, gf, bf);
    let h = 0;
    if (d) h = max === rf ? 60 * (((gf - bf) / d) % 6) : max === gf ? 60 * ((bf - rf) / d + 2) : 60 * ((rf - gf) / d + 4);
    return [(h + 360) % 360, max ? d / max : 0, max];
}
function hsvToRgb(h, s, v) {
    const f = (n) => {
        const k = (n + h / 60) % 6;
        return Math.round((v - v * s * Math.max(0, Math.min(k, 4 - k, 1))) * 255);
    };
    return [f(5), f(3), f(1)];
}
