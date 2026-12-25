/**
 * Тонкая обёртка над fetch для нашего Ktor-бэкенда (/api/*). На
 * любой ответ, отличный от 2xx, кидает ApiError — у него есть
 * `error.code`, по которому удобно ветвиться («madi_unavailable» и т.п.).
 */
import { t } from './i18n.js';

export class ApiError extends Error {
    constructor(message, code, status, details = {}) {
        super(message);
        this.code = code;
        this.status = status;
        // Тело ответа целиком: у ошибок маршрута там unresolved и input.
        this.details = details;
    }
}

/** Недоступность МАДИ показываем подсказкой про VPN (`key`), а не сырым текстом ошибки. */
export function errorText(e, key = 'networkErrorMessage') {
    return e instanceof ApiError && e.code === 'madi_unavailable'
        ? t(key)
        : (e?.message || t('loadingError'));
}

const REQUEST_TIMEOUT_MS = 30000;

async function request(path, { method = 'GET', body, query, headers } = {}) {
    let url = path;
    if (query) {
        const params = new URLSearchParams();
        for (const [k, v] of Object.entries(query)) {
            if (v !== undefined && v !== null) params.set(k, String(v));
        }
        const qs = params.toString();
        if (qs) url += (url.includes('?') ? '&' : '?') + qs;
    }
    const opts = { method, headers: { ...headers } };
    // Сервер, который принял соединение и молчит (так выглядят блокировки),
    // без таймаута держал бы крутилку вечно — ни ошибки, ни «повторить».
    // Запас с учётом перебора выходов к МАДИ на сервере.
    if (typeof AbortSignal !== 'undefined' && AbortSignal.timeout) opts.signal = AbortSignal.timeout(REQUEST_TIMEOUT_MS);
    if (body !== undefined) {
        opts.headers['Content-Type'] = 'application/json';
        opts.body = JSON.stringify(body);
    }
    const res = await fetch(url, opts);
    const text = await res.text();
    let json = null;
    if (text) {
        try { json = JSON.parse(text); } catch { /* пусть остаётся null */ }
    }
    if (!res.ok) {
        const err = json || {};
        throw new ApiError(err.error || res.statusText, err.code || 'http_error', res.status, err);
    }
    return json;
}

export const api = {
    // Расписание и группы
    groups:          ()        => request('/api/groups'),
    // Группа – целиком: прежний id МАДИ отдаёт другой группе, и нынешний сервер находит по имени.
    // linkName – имя из ссылки, пока его не проверил справочник.
    schedule:        ({ id, name, linkName }) => request(`/api/groups/${id}/schedule`, { query: { name: linkName || name } }),
    exams:           ({ id, name, linkName }) => request(`/api/groups/${id}/exams`, { query: { name: linkName || name } }),
    // selection — выбор учебного графика: по нему сервер пропускает праздники
    // и выгружает до конца теории.
    scheduleIcsUrl:  ({ id, name, linkName }, selection) => `/api/groups/${id}/schedule.ics?` +
        new URLSearchParams({ name: linkName || name, ...(selection || {}) }),
    weekType:        ()        => request('/api/week-type'),
    weekCalendar:    ()        => request('/api/week-calendar'),

    // Календарь учебного процесса
    calendarLevels:    ()         => request('/api/calendar/levels'),
    calendarSelectors: (levelId)  => request('/api/calendar/selectors', { query: { levelId } }),
    calendar:          (sel)      => request('/api/calendar', { method: 'POST', body: sel }),

    // Учебный план
    curriculumLevels:    ()         => request('/api/curriculum/levels'),
    curriculumSelectors: (levelId)  => request('/api/curriculum/selectors', { query: { levelId } }),
    curriculum:          (sel)      => request('/api/curriculum', { method: 'POST', body: sel }),

    // Преподаватели
    teachers:        ()           => request('/api/teachers'),
    // Ключ «фамилия|инициалы» → полное ФИО с madi.ru (кафедры навигатора).
    teacherFullNames: ()          => request('/api/teachers/full-names'),
    teacherSchedule: (id, name)   => request(`/api/teachers/${id}/schedule`, { query: { name } }),
    teacherExams:    (id, name)   => request(`/api/teachers/${id}/exams`, { query: { name } }),

    // Заочка — статические JSON, сгенерированные скрапером
    // (tools/zaoch-scraper). Отдаются как обычная статика webapp.
    zaochIndex:      ()               => request('/assets/generated/zaoch/index.json'),
    zaochTables:     (section, period) => request(`/assets/generated/zaoch/${section}_${period}.json`),

    // Новости
    news:            ()           => request('/api/news'),
    newsArticle:     (slug)       => request(`/api/news/${encodeURIComponent(slug)}`),

    // Рейтинги групп и платформ за 1, 7 или 30 дней и донатеры
    ratings:         (days)       => request('/api/ratings', { query: { days } }),

    // Уведомления от бота (только в Telegram): чьи — сервер узнаёт по initData.
    notifications: {
        get:    (initData)        => request('/api/notifications/me', { headers: { 'X-Telegram-Init-Data': initData } }),
        put:    (initData, state) => request('/api/notifications/me', { method: 'PUT', body: state, headers: { 'X-Telegram-Init-Data': initData } }),
        // Только группа и график включённых уведомлений: выключенные не включает.
        patch:  (initData, target) => request('/api/notifications/me', { method: 'PATCH', body: target, headers: { 'X-Telegram-Init-Data': initData } }),
    },

    // Indoor-навигация. Эндпоинты доступны только если на сервере подключён
    // NAV_DATA_DIR; в dev без данных все три вернут 404. Метка client=web —
    // демо-гейт: сервер отдаёт навигацию только webapp-клиенту (нативное
    // приложение метку не шлёт, поэтому у него навигация скрыта).
    // Копии документов с madi.ru и графики пересдач (tools/madi-materials).
    materials: {
        kafedras: ()               => request('/api/materials/kafedras'),
        search:   (q, kafedra)     => request('/api/materials/search', { query: { q, kafedra } }),
        ofSubject: (name)          => request('/api/materials/subject', { query: { name } }),
    },
    retakes: (query) => request('/api/retakes', { query }),
    // База знаний: вопросы студентов с ответами (server kb/KnowledgeRoutes.kt).
    kb: {
        search:     (q, category, exclude) => request('/api/kb/search', { query: { q, category, exclude } }),
        categories: ()                     => request('/api/kb/categories'),
        get:        (id)                   => request(`/api/kb/${encodeURIComponent(id)}`),
    },
    // Переклички старосты; `headers` – подпись соцсети. Методы – в rollcall.js.
    rollcall:        (path, headers, opts) => request(`/api/rollcall${path}`, { ...opts, headers }),
    // Занятость аудиторий по всему МАДИ; 503 rooms_not_ready — сервер ещё собирает.
    rooms: {
        search: (q) => request('/api/rooms/search', { query: { q } }),
    },
    navigation: {
        buildings: ()                                => request('/api/navigation/buildings', { query: { client: 'web' } }),
        search:    (q, limit = 10, from)             => request('/api/navigation/search', { query: { q, limit, from, client: 'web' } }),
        // Какие из кабинетов есть на схемах: room повторяется, поэтому строку собираем сами.
        known:     (rooms)                           => request('/api/navigation/known?'
            + new URLSearchParams(rooms.map(r => ['room', r])), { query: { client: 'web' } }),
        // stats=1 – сервер может записать точку, которую не нашёл; без согласия на статистику не шлём.
        route:     (from, to, stats = false)         => request('/api/navigation/route', { query: { from, to, stats: stats ? 1 : null, client: 'web' } }),
        // Карточка кабинета: имя, этаж, кафедры. id — узел или имя кабинета.
        room:      (id)                              => request('/api/navigation/room', { query: { id, client: 'web' } }),
        // Полезные точки всех корпусов для значков на планах.
        pois:      ()                                => request('/api/navigation/pois', { query: { client: 'web' } }),
        // Сеть коридоров этажа — только для режима разбора маршрута.
        graph:     (building, floor)                 => request('/api/navigation/graph', { query: { building, floor, client: 'web' } }),
        // Не request(): тот парсит ответ как JSON, а тут SVG. Отдаём URL — его подставляют в <img>.
        qrUrl:     (from, to)                       =>
            '/api/navigation/qr?' + new URLSearchParams({ from, to, client: 'web' }),
    },
};
