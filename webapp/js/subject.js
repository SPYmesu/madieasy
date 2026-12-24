// Субъект расписания и объединение источников — зеркало
// shared/.../data/model/ScheduleSubject.kt. Субъект в webapp:
//   { kind: 'group',      name, id }          — очная группа
//   { kind: 'extramural', name }              — заочная группа
//   { kind: 'teacher', displayName, fullTimeId, fullTimeName, extramuralKey }

export function subjectDisplayName(s) {
    if (!s) return null;
    return s.kind === 'teacher' ? s.displayName : s.name;
}

// ФИО без хвоста «(Кафедра)» — для показа. Ключ поиска в заочном
// источнике остаётся сырым, а имя на экране — чистое.
export function stripKafedra(name) {
    return name.split('(')[0].trim();
}

// Ключ «фамилия|инициалы» для матчинга «Аббасов Э.М.» и
// «Аббасов Эльшан Магеррам оглы (Кафедра)» (зеркало normalizeTeacherKey).
// «Ё» — как «е»: madi.ru пишет «Подберёзкин», расписание — «Подберезкин».
export function normalizeTeacherKey(name) {
    const clean = name.split('(')[0].trim().replace(/ё/g, 'е').replace(/Ё/g, 'Е');
    const parts = clean.split(/\s+/).filter(Boolean);
    if (!parts.length) return name.trim().toLowerCase();
    const surname = parts[0].toLowerCase();
    const initials = parts.slice(1).flatMap(tok =>
        tok.includes('.')
            ? [...tok].filter(c => /\p{L}/u.test(c))
            : (tok.match(/\p{L}/u) ? [tok.match(/\p{L}/u)[0]] : [])
    ).map(c => c.toLowerCase()).slice(0, 2).join('');
    return surname + '|' + initials;
}

// Группа из ссылки по справочнику: сначала по имени – id в старой ссылке мог достаться другой группе.
// Имени в справочнике нет – верим id.
export function groupFromLink(groups, id, name) {
    const named = groups.filter(g => g.name === name);
    return named.find(g => g.id === id) || named[0] || groups.find(g => g.id === id) || null;
}

// Справочник назвал не ту группу, которую просила ссылка: загруженное по ней – не про эту группу.
export const linkMissed = (subject, found) =>
    found.id !== subject.id || (!!subject.linkName && subject.linkName !== found.name);

// Очные (api.groups(): {id,name}) + заочные имена → единый список выбора.
export function mergeGroupChoices(fullTime, extramural) {
    const known = new Set(fullTime.map(g => g.name));
    const out = fullTime.map(g => ({ name: g.name, fullTimeId: g.id, isExtramural: false }));
    for (const name of extramural) {
        if (!known.has(name)) out.push({ name, fullTimeId: null, isExtramural: true });
    }
    return out.sort((a, b) => a.name.localeCompare(b.name, 'ru'));
}

// Очные (api.teachers(): {id,name}) + заочные ключи → единый список,
// матч по ФИО, полное имя из заочного источника, иначе из fullNames
// (ключ → ФИО с madi.ru), иначе короткое из расписания.
export function mergeTeachers(fullTime, extramuralKeys, fullNames = {}) {
    const byKey = new Map();
    for (const t of fullTime) {
        const base = normalizeTeacherKey(t.name);
        // Однофамильцы с теми же инициалами, но разными id – разные люди: не схлопываем
        // (иначе ссылка и поиск теряли одного). Заочный ключ и полное ФИО – первому:
        // чьё оно из двух, по ключу не понять.
        const prev = byKey.get(base);
        const namesake = !!prev && prev.fullTimeId !== t.id;
        byKey.set(namesake ? `${base}#${t.id}` : base, {
            displayName: (namesake ? null : fullNames[base]) || t.name, fullTimeId: t.id, fullTimeName: t.name, extramuralKey: null,
        });
    }
    for (const raw of extramuralKeys) {
        const key = normalizeTeacherKey(raw);
        const ex = byKey.get(key);
        byKey.set(key, ex
            ? { ...ex, displayName: stripKafedra(raw), extramuralKey: raw }
            : { displayName: stripKafedra(raw), fullTimeId: null, fullTimeName: null, extramuralKey: raw });
    }
    return [...byKey.values()].sort((a, b) => a.displayName.localeCompare(b.displayName, 'ru'));
}

// Преподаватель из объединённого списка по имени с карточки пары: у очной
// пары оно короткое, у заочной — полное и с кафедрой. Зеркало findTeacher в shared.
export function findTeacher(merged, name) {
    const key = normalizeTeacherKey(name);
    // Однофамильцев по имени с карточки не различить (id там нет) – null, и вызывающий
    // откроет поиск по имени, где видны оба, а не расписание первого попавшегося.
    const matches = merged.filter(t => normalizeTeacherKey(t.displayName) === key);
    return matches.length === 1 ? matches[0] : null;
}

/**
 * Роут расписания преподавателя: id (или «_», если очного нет), а полное
 * имя, очное имя и заочный ключ — в query. Живёт здесь, а не в экране
 * поиска: тем же роутом открывается преподаватель с карточки пары.
 */
export function teacherHref(teacher) {
    const q = new URLSearchParams();
    q.set('name', teacher.displayName);
    if (teacher.fullTimeName) q.set('ftName', teacher.fullTimeName);
    if (teacher.extramuralKey) q.set('exKey', teacher.extramuralKey);
    const id = teacher.fullTimeId != null ? teacher.fullTimeId : '_';
    return `#/settings/teacher/${id}?${q.toString()}`;
}

/**
 * Квери старой ссылки «Поделиться» `?teacher=<id>&name=…` → хэш расписания
 * преподавателя, иначе null. Новые ссылки короткие (share-link.js), а старые уже разосланы.
 */
export function teacherHashFromQuery(params) {
    const id = params.get('teacher');
    const displayName = params.get('name');
    if (!id || !displayName) return null;
    const fullTimeId = /^\d+$/.test(id) ? Number(id) : null;
    return teacherHref({
        displayName,
        fullTimeId,
        fullTimeName: params.get('ftName') || '',
        extramuralKey: params.get('exKey') || '',
    });
}

const RU_DATE = /(\d{2})\.(\d{2})\.(\d{4})/;

// Дата вида «22.09.2025» из строки-раздела → ключ 'YYYY-MM-DD'.
export function parseZaochDate(raw) {
    const m = RU_DATE.exec(raw || '');
    if (!m) return null;
    return `${m[3]}-${m[2]}-${m[1]}`;
}

// Сырая таблица (строка 0 — заголовки) → пары с датами.
// Колонки: 0 день+дата, 1 время, 2 дисциплина, 3 препод/группа, 4 аудитория.
export function parseZaochLessons(table, isExam = false) {
    const out = [];
    for (const row of (table || []).slice(1)) {
        const date = parseZaochDate(row[0]);
        if (!date) continue;
        out.push({
            date,
            time: (row[1] || '').trim(),
            subject: (row[2] || '').trim(),
            who: (row[3] || '').trim(),
            room: (row[4] || '').trim(),
            isExam,
        });
    }
    return out;
}

export const ZAOCH_GROUP_SECTIONS = ['17', '18'];
export const ZAOCH_TEACHER_SECTIONS = ['15', '16'];
const EXAM_SECTIONS = new Set(['18', '16']);

// Уникальные ключи секции по обоим периодам — зеркало
// ZaochRepository.keysOf. index.sections[section].periods = { period: [key] }.
// Ключ может быть только в сессионной секции: к основной (всегда, чтобы список не пустел,
// пока новый год не выложен) добавляются неустаревшие остальные.
function zaochKeysOf(index, sections) {
    const set = new Set();
    for (const [i, section] of sections.entries()) {
        if (i > 0 && isZaochSectionStale(index, section)) continue;
        const periods = index?.sections?.[section]?.periods || {};
        for (const arr of Object.values(periods)) for (const k of (arr || [])) set.add(k);
    }
    return [...set].sort((a, b) => a.localeCompare(b, 'ru'));
}

// Заочные группы (секция 17) и преподаватели (секция 15) — для единых
// списков выбора. При отсутствии индекса возвращают пустой список.
export async function loadZaochGroupKeys(api) {
    try { return zaochKeysOf(await api.zaochIndex(), ZAOCH_GROUP_SECTIONS); } catch { return []; }
}
export async function loadZaochTeacherKeys(api) {
    try { return zaochKeysOf(await api.zaochIndex(), ZAOCH_TEACHER_SECTIONS); } catch { return []; }
}

/**
 * Единый список преподавателей. Без очного списка — ошибка; заочные и полные
 * ФИО — по возможности: их нет, и список просто короче или с короткими именами.
 */
export async function loadAllTeachers(api, { forShareLink = false, fullTimeOptional = false } = {}) {
    // forShareLink: необязательные источники ждутся не дольше 5 с – висящий (а не упавший)
    // не должен съесть общий таймаут короткой ссылки и увести в поиск.
    // fullTimeOptional: ссылке на заочного (по хешу) хватит заочного индекса, даже если справочник МАДИ лёг.
    const optional = (request, fallback) => {
        const safe = request.catch(() => fallback);
        return forShareLink ? Promise.race([safe, new Promise(resolve => setTimeout(resolve, 5000, fallback))]) : safe;
    };
    const [fullTime, extramural, fullNames] = await Promise.all([
        fullTimeOptional ? optional(api.teachers(), []) : api.teachers(),
        // Ссылке по хешу заочный индекс не вспомогательный, а единственный нужный – ему общий срок ссылки.
        fullTimeOptional ? loadZaochTeacherKeys(api) : optional(loadZaochTeacherKeys(api), []),
        optional(api.teacherFullNames(), {}),
    ]);
    return mergeTeachers(fullTime || [], extramural, fullNames || {});
}

// Год начала учебного года, в который попадает дата: новый идёт с 1 сентября.
export function academicYearStart(date) {
    return date.getMonth() >= 8 ? date.getFullYear() : date.getFullYear() - 1;
}

// Секция снята за прошлый учебный год — зеркало ZaochIndex.isStale.
// Год берётся из секции, в старых индексах — общий; неизвестен — не прошлый.
export function isZaochSectionStale(index, section, today = new Date()) {
    const raw = index?.sections?.[section]?.year ?? index?.year;
    const m = raw && /\d{4}/.exec(raw);
    return !!m && Number(m[0]) < academicYearStart(today);
}

// Все заочные пары ключа по секциям и обоим периодам (через api.zaochTables).
// Секции за прошлый учебный год пропускаются. Сбой сети пробрасывается:
// пустой список означает «МАДИ ещё не выложил», а не «не загрузилось».
export async function loadZaochLessons(api, sections, key) {
    const index = await api.zaochIndex();
    const out = [];
    for (const section of sections) {
        if (isZaochSectionStale(index, section)) continue;
        for (const period of ['1', '2']) {
            const tables = await api.zaochTables(section, period);
            const t = tables && tables[key];
            if (t) out.push(...parseZaochLessons(t, EXAM_SECTIONS.has(section)));
        }
    }
    return out;
}

// ---- Поиск по спискам групп и преподавателей ----

const LATIN = "qwertyuiop[]asdfghjkl;'zxcvbnm,.`";
const CYRILLIC = 'йцукенгшщзхъфывапролджэячсмитьбюё';
const compactName = (s) => s.toLowerCase().replace(/ё/g, 'е').replace(/[\s.\-]/g, '');
const nameWords = (s) => s.toLowerCase().replace(/ё/g, 'е').split(/[\s.]+/).filter(Boolean);
const latinToCyrillic = (s) => [...s.toLowerCase()].map(c => { const i = LATIN.indexOf(c); return i >= 0 ? CYRILLIC[i] : c; }).join('');

/** «фурсов сергей» ↔ «Фурсов С.Б.»: слово запроса — начало слова имени или слово начинается с инициала. */
function initialsMatch(name, query) {
    const n = nameWords(name);
    const w = nameWords(query);
    if (w.length < 2 || w.length > n.length) return false;
    return w.every((word, i) => n[i].startsWith(word) || (n[i].length === 1 && word.startsWith(n[i])));
}

/**
 * Подходит ли `name` под `query` — зеркало `searchMatches` из shared: не важны
 * регистр, «ё», пробелы, точки, раскладка («2,bdn1»), полное имя вместо инициалов.
 */
export function searchMatches(name, query) {
    const q = String(query || '').trim();
    if (!q) return true;
    return [...new Set([q, latinToCyrillic(q)])].some(v =>
        compactName(name).includes(compactName(v)) || initialsMatch(name, v));
}
