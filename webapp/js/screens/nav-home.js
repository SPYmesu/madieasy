/**
 * Главный экран навигатора `#/nav`: точка старта, ближайшие туалет,
 * гардероб и прочее, маршрут до своей пары, недавние и поиск с картой снизу.
 * Отсюда уходят на маршрут
 * `#/nav?from=…&to=…` и на планы корпуса `#/nav?building=…`.
 */
import { el, topBar, scaffold, openSheet } from '../components.js';
import { isTabRoot } from '../tab-bar.js';
import { api } from '../api.js';
import { t } from '../i18n.js';
import { back, navigate } from '../router.js';
import { appState } from '../main.js';
import { icons } from '../icons.js';
import { store, CACHE_KEYS } from '../cache.js';
import {
    todayLocal, dayIndex, findDaySchedule, shouldShowLesson, weekTypeForDate,
    fallbackWeekType, currentMinutes, parseTimeRange,
} from '../dateutil.js';
import { DEFAULT_NAV_FROM, firstRoomToken, whenRoutable } from '../nav-helpers.js';
import { pickNavLesson } from '../nav-route.js';
import { createSearchInput, layerLabel, loadPois, poiIcon, shortPointName } from './navigation.js';

const RECENT_KEY = 'nav.recent';
const RECENT_MAX = 5;
/** Кнопка карты открывает главный корпус, соседние переключаются в колонке этажей. */
const DEFAULT_MAP_BUILDING = 'glk';

/**
 * Кнопки мест под точкой старта. Туалет ведёт сразу к ближайшему — его
 * выбирать незачем; остальное открывает список, чтобы выбрать точнее.
 * «Еда» собирает столовые, буфеты и автоматы. Подпись — `navPoi_<key>`,
 * значок — первой категории группы.
 */
const PLACE_GROUPS = [
    { key: 'wc-m', categories: ['wc-m'], nearest: true },
    { key: 'wc-f', categories: ['wc-f'], nearest: true },
    { key: 'food', categories: ['canteen', 'food', 'coffee'] },
    { key: 'coworking', categories: ['coworking'] },
    { key: 'wardrobe', categories: ['wardrobe'] },
    { key: 'library', categories: ['library'] },
    { key: 'atm', categories: ['atm'] },
];

function readRecent() {
    try {
        const list = JSON.parse(localStorage.getItem(RECENT_KEY));
        return Array.isArray(list) ? list : [];
    } catch {
        return [];
    }
}

/** Запоминает построенный маршрут в «Недавние»: свежий сверху, без повторов. */
export function rememberRoute(route) {
    const entry = {
        from: route.from.id,
        to: route.to.id,
        fromName: route.from.displayName,
        toName: route.to.displayName,
        toLayer: route.to.building && route.to.floor != null ? `${route.to.building}:${route.to.floor}` : 'campus',
    };
    const list = [entry, ...readRecent().filter(r => !(r.from === entry.from && r.to === entry.to))].slice(0, RECENT_MAX);
    try { localStorage.setItem(RECENT_KEY, JSON.stringify(list)); } catch {}
}

const routeHash = (from, to, src) => `#/nav?from=${encodeURIComponent(from)}&to=${encodeURIComponent(to)}&src=${src}`;

export function renderNavHome(params) {
    let from = params.from || DEFAULT_NAV_FROM;
    let fromName = '';

    const recent = readRecent();
    const lesson = lessonForRoute();

    // Точка старта сверху: в покое показывает имя. Тап очищает поле (имя
    // остаётся подсказкой) и сразу открывает список, откуда обычно идут.
    // Ушли из поля без выбора — имя возвращается.
    const fromInput = createSearchInput({
        kind: 'from',
        placeholder: t('navFromHint'),
        onPick: (id, point) => { from = id; setFromName(point?.displayName || id); },
        onClear: () => fromInput.setValue(''),
        presets: () => startPresets(lesson, recent).then(list => list.filter(p => p.id !== from)),
    });
    const fromField = fromInput.root.querySelector('input');
    const setFromName = (name) => { fromName = name; fromField.placeholder = name; };
    fromField.addEventListener('focus', () => { fromInput.setValue(''); fromInput.showPresets(); });
    fromField.addEventListener('blur', () => setTimeout(() => fromInput.setValue(fromName), 200));
    pointName(from).then(name => {
        setFromName(name);
        if (document.activeElement !== fromField) fromInput.setValue(name);
    });

    const toInput = createSearchInput({
        kind: 'to',
        placeholder: t('navWhatSearch'),
        from: () => from,
        onPick: (to, point) => navigate(routeHash(from, to, point?.person ? 'teacher' : 'search')),
        onClear: () => toInput.setValue(''),
    });

    const categoriesHost = el('div.nav-cats');
    const lessonHost = el('div');

    const screen = scaffold({
        topBar: topBar({ title: t('tabNavigator'), onBack: isTabRoot() ? null : back }),
        // Колонка шириной с поиск снизу: на широком экране всё по центру.
        children: el('div.nav-home-col', null,
            el('div.nav-start', null, el('small', null, t('navFromHint')), fromInput.root),
            categoriesHost,
            lessonHost,
            recent.length ? el('h2.menu-section-title', null, t('navRecent')) : null,
            recent.length ? el('div.nav-recent', null, ...recent.map(r =>
                el('button.nav-recent-row', { type: 'button', onClick: () => navigate(routeHash(r.from, r.to, 'recent')) },
                    el('span.nav-recent-ic', null, icons.msHistory()),
                    el('span.nav-recent-text', null, recentTitle(r), el('span', null, layerLabel(r.toLayer))),
                ))) : null,
        ),
    });
    // Поиск снизу, вне прокрутки: закреплён над таббаром, как в картах.
    const bar = el('div.nav-home-bar', null,
        el('div.nav-home-search', null,
            el('button.icon-btn', {
                type: 'button',
                onClick: () => navigate(`#/nav?building=${DEFAULT_MAP_BUILDING}`),
                'aria-label': t('navOpenMap'),
                title: t('navOpenMap'),
            }, icons.msMap()),
            toInput.root,
        ),
    );
    screen.appendChild(bar);
    // Пока выбирают точку старта, поиск снизу уезжает вместе с таббаром и не спорит со списком.
    fromField.addEventListener('focus', () => bar.classList.add('is-away'));
    fromField.addEventListener('blur', () => bar.classList.remove('is-away'));

    // Кнопки только тех групп, что есть на планах: банкомат появится сам вместе с данными.
    loadPois().then(pois => {
        categoriesHost.replaceChildren(...PLACE_GROUPS.flatMap(group => {
            const points = pois.filter(p => group.categories.includes(p.category));
            if (!points.length) return [];
            const title = t(`navPoi_${group.key}`);
            const onClick = group.nearest
                ? () => navigate(routeHash(from, `nearest:${group.key}`, 'category'))
                : () => openPlacesSheet(title, points, (id) => navigate(routeHash(from, id, 'category')));
            return [el('button.nav-cat', { type: 'button', onClick },
                el('span.nav-cat-ic', null, poiIcon(group.categories[0])),
                el('span', null, title),
            )];
        }));
    });

    lesson.then(found => {
        if (!found) return;
        const room = firstRoomToken(found.lesson.room);
        whenRoutable(room, () => {
            lessonHost.replaceChildren(el('section.nav-lesson-card', null,
                el('small', null, `${t(found.current ? 'navLessonNow' : 'navLessonNext')} · ${found.lesson.time}`),
                el('h3', null, found.lesson.subject),
                el('button.btn.btn-primary.nav-lesson-go', { type: 'button', onClick: () => navigate(routeHash(from, room, 'lesson')) },
                    icons.icFootprints(), t('navRouteTo', { room })),
            ));
        });
    });

    return screen;
}

/** Шторка со всеми точками группы по корпусам и этажам; выбор строит маршрут. */
function openPlacesSheet(title, points, onPick) {
    const sorted = [...points].sort((a, b) => a.building.localeCompare(b.building) || a.floor - b.floor);
    const sheet = el('div.bottom-sheet.nav-places-sheet');
    const close = openSheet(sheet);
    sheet.append(
        el('div.bottom-sheet-handle'),
        el('div.lesson-sheet-subject', null, title),
        el('div.nav-recent', null, ...sorted.map(p => {
            const where = layerLabel(`${p.building}:${p.floor}`);
            return el('button.nav-recent-row', { type: 'button', onClick: () => { close(); onPick(p.id); } },
                el('span.nav-recent-ic', null, poiIcon(p.category)),
                el('span.nav-recent-text', null, el('b', null, shortPointName(p.displayName, where)), el('span', null, where)),
            );
        })),
    );
}

/**
 * Что предложить в пустом поле «Откуда»: кабинет идущей пары, входы
 * корпусов и места из недавних маршрутов, без повторов.
 */
async function startPresets(lesson, recent) {
    const [found, entrances] = await Promise.all([
        lesson,
        // Входы ищутся по слову из названий на сервере (они там русские); «у входа» в
        // имени туалета тоже находится — оставляем только сами входы.
        api.navigation.search('вход', 10).then(r => r.filter(p => p.id.startsWith('main-entrance'))).catch(() => []),
    ]);
    const room = found?.current ? firstRoomToken(found.lesson.room) : null;
    const roomPoint = room
        ? await api.navigation.search(room, 1).then(r => (r[0]?.id === room ? r[0] : null)).catch(() => null)
        : null;
    const list = [
        ...(roomPoint ? [{ ...roomPoint, meta: t('navLessonNow') }] : []),
        ...entrances,
        ...recent.flatMap(r => [
            { id: r.to, displayName: r.toName, meta: layerLabel(r.toLayer) },
            { id: r.from, displayName: r.fromName },
        ]),
    ];
    const seen = new Set();
    return list.filter(p => p.displayName && !seen.has(p.id) && seen.add(p.id));
}

/**
 * «Откуда → куда»: без точки отправления маршруты в одну цель из разных мест
 * выглядели одинаково. Записи до появления fromName дописывают имя по id.
 */
function recentTitle(r) {
    const fromName = el('span.nav-recent-from', null, r.fromName || '');
    if (!r.fromName) pointName(r.from).then(name => { fromName.textContent = name; });
    return el('b', null, fromName, ' → ', r.toName);
}

/** Имя точки для поля «Откуда»: id главного входа человеку ничего не скажет. */
function pointName(id) {
    return api.navigation.search(id, 1)
        .then(found => (found[0]?.id === id ? found[0].displayName : id))
        .catch(() => id);
}

/**
 * Идущая или следующая сегодня пара очной группы. Расписание берём из
 * кэша экрана расписания, а в WebView приложения его нет — тогда из сети.
 */
async function lessonForRoute() {
    const group = appState.selectedGroup.get();
    if (!group) return null;
    try {
        const cached = await store.getJson(CACHE_KEYS.schedule, null).catch(() => null);
        let schedule = cached?.groupId === group.id ? cached.schedule : null;
        let weekType = cached?.groupId === group.id ? cached.weekType : 'UNKNOWN';
        let weekCalendar = cached?.groupId === group.id ? cached.weekCalendar : [];
        if (!schedule) {
            const [fresh, wt, wc] = await Promise.all([
                api.schedule(group.id),
                api.weekType().catch(() => ({ type: 'UNKNOWN' })),
                api.weekCalendar().catch(() => []),
            ]);
            schedule = fresh;
            weekType = wt.type || 'UNKNOWN';
            weekCalendar = Array.isArray(wc) ? wc : [];
        }
        const today = todayLocal();
        let type = weekTypeForDate(today, today, weekType, weekCalendar);
        if (type === 'UNKNOWN') type = fallbackWeekType(today);
        const lessons = (findDaySchedule(schedule, dayIndex(today))?.lessons || []).filter(l => shouldShowLesson(l, type));
        return pickNavLesson(lessons, currentMinutes(), parseTimeRange);
    } catch {
        return null;
    }
}
