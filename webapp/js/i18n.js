/**
 * Локализация. Грузим строки из /assets/generated/i18n.json — его
 * генерит таск :server:generateWebappAssets из shared/.../Strings.kt.
 *
 * Как пользоваться:
 *   await initI18n('ru');
 *   t('scheduleTitle')                 → 'Расписание'
 *   t('yearTransitionMessage', { old: 'A', new: 'B' })  → 'Сейчас выбрана группа A. Переключиться на B?'
 *   currentStrings()                   → весь объект Strings
 */

let strings = null;
let currentLang = 'ru';
let bundle = null; // { ru: {...}, en: {...}, ar: {...}, fr: {...} }

export async function loadBundle() {
    if (bundle) return bundle;
    const res = await fetch('/assets/generated/i18n.json', { cache: 'no-cache' });
    if (!res.ok) throw new Error(`i18n.json HTTP ${res.status}`);
    bundle = await res.json();
    // `Strings.daysFull` и `daysShort` в Kotlin — это вычисляемые
    // геттеры, kotlinx.serialization их не сохраняет. Поэтому
    // пересобираем их из семи отдельных полей: тогда остальной код
    // может использовать `s.daysFull[i]` так же, как и в Compose.
    for (const lang of Object.keys(bundle)) {
        const b = bundle[lang];
        Object.defineProperty(b, 'daysFull', {
            get: () => [b.dayMonday, b.dayTuesday, b.dayWednesday, b.dayThursday, b.dayFriday, b.daySaturday, b.daySunday],
            enumerable: false,
        });
        Object.defineProperty(b, 'daysShort', {
            get: () => [b.dayMondayShort, b.dayTuesdayShort, b.dayWednesdayShort, b.dayThursdayShort, b.dayFridayShort, b.daySaturdayShort, b.daySundayShort],
            enumerable: false,
        });
    }
    return bundle;
}

export async function initI18n(lang) {
    await loadBundle();
    setLanguage(lang || currentLang);
}

export function setLanguage(lang) {
    if (!bundle) throw new Error('i18n bundle not loaded');
    if (!bundle[lang]) lang = 'ru';
    currentLang = lang;
    strings = bundle[lang];
    document.documentElement.lang = lang;
    document.documentElement.dir = lang === 'ar' ? 'rtl' : 'ltr';
}

export function getLanguage() {
    return currentLang;
}

export function currentStrings() {
    return strings;
}

/** Возвращает перевод для `key`. По желанию подставляет `{name}`-токены из params. */
export function t(key, params) {
    if (!strings) return key;
    // Строки сверх лимита полей Strings лежат в словаре texts.
    let v = strings[key] ?? strings.texts?.[key];
    if (v === undefined) return key;
    if (params) {
        for (const [name, value] of Object.entries(params)) {
            v = v.split('{' + name + '}').join(value);
        }
    }
    return v;
}

// Русские правила склонения количественных числительных — точно
// такие же, как в shared/Strings.pluralize().
export function pluralize(n, one, few, many) {
    const mod10 = n % 10;
    const mod100 = n % 100;
    if (mod10 === 1 && mod100 !== 11) return one;
    if (mod10 >= 2 && mod10 <= 4 && (mod100 < 12 || mod100 > 14)) return few;
    return many;
}

export function formatDuration(totalMinutes) {
    if (!strings) return `${totalMinutes}m`;
    const h = Math.floor(totalMinutes / 60);
    const m = totalMinutes % 60;
    const parts = [];
    if (h > 0) parts.push(`${h} ${pluralize(h, strings.hourOne, strings.hourFew, strings.hourMany)}`);
    if (m > 0 || h === 0) parts.push(`${m} ${pluralize(m, strings.minuteOne, strings.minuteFew, strings.minuteMany)}`);
    return parts.join(' ');
}
