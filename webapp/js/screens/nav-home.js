/**
 * Главный экран навигатора `#/nav`: точка старта, ближайшие туалет,
 * гардероб и прочее, маршрут до своей пары, недавние и поиск с картой снизу.
 * Отсюда уходят на маршрут
 * `#/nav?from=…&to=…` и на планы корпуса `#/nav?building=…`.
 */
import { el, topBar, scaffold } from '../components.js';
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
import { createSearchInput, layerLabel, poiCategories, poiIcon } from './navigation.js';

const RECENT_KEY = 'nav.recent';
const RECENT_MAX = 5;
/** Кнопка карты открывает главный корпус, соседние переключаются в колонке этажей. */
const DEFAULT_MAP_BUILDING = 'glk';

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

const routeHash = (from, to) => `#/nav?from=${encodeURIComponent(from)}&to=${encodeURIComponent(to)}`;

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
        onPick: (to) => navigate(routeHash(from, to)),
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
                el('button.nav-recent-row', { type: 'button', onClick: () => navigate(routeHash(r.from, r.to)) },
                    el('span.nav-recent-ic', null, icons.msHistory()),
                    el('span.nav-recent-text', null, recentTitle(r), el('span', null, layerLabel(r.toLayer))),
                ))) : null,
        ),
    });
    // Поиск снизу, вне прокрутки: закреплён над таббаром, как в картах.
    screen.appendChild(el('div.nav-home-bar', null,
        el('div.nav-home-search', null,
            el('button.icon-btn', {
                type: 'button',
                onClick: () => navigate(`#/nav?building=${DEFAULT_MAP_BUILDING}`),
                'aria-label': t('navOpenMap'),
                title: t('navOpenMap'),
            }, icons.msMap()),
            toInput.root,
        ),
    ));

    // Кнопки только тех категорий, что есть на планах: банкомат появится сам вместе с данными.
    poiCategories().then(list => {
        categoriesHost.replaceChildren(...list.map(c =>
            el('button.nav-cat', { type: 'button', onClick: () => navigate(routeHash(from, `nearest:${c}`)) },
                el('span.nav-cat-ic', null, poiIcon(c)),
                el('span', null, t(`navPoi_${c}`)),
            )));
    });

    lesson.then(found => {
        if (!found) return;
        const room = firstRoomToken(found.lesson.room);
        whenRoutable(room, () => {
            lessonHost.replaceChildren(el('section.nav-lesson-card', null,
                el('small', null, `${t(found.current ? 'navLessonNow' : 'navLessonNext')} · ${found.lesson.time}`),
                el('h3', null, found.lesson.subject),
                el('button.btn.btn-primary.nav-lesson-go', { type: 'button', onClick: () => navigate(routeHash(from, room)) },
                    icons.icFootprints(), t('navRouteTo', { room })),
            ));
        });
    });

    return screen;
}

/**
 * Что предложить в пустом поле «Откуда»: кабинет идущей пары, входы
 * корпусов и места из недавних маршрутов, без повторов.
 */
async function startPresets(lesson, recent) {
    const [found, entrances] = await Promise.all([
        lesson,
        // Входы ищутся по слову из названий на сервере — они там русские.
        api.navigation.search('вход', 10).catch(() => []),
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
