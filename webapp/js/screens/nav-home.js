/**
 * Главный экран навигатора `#/nav`: куда идём, откуда, маршрут до своей
 * пары, недавние маршруты и планы корпусов. Отсюда уходят на маршрут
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
import { createSearchInput, loadBuildings, layerLabel } from './navigation.js';

const RECENT_KEY = 'nav.recent';
const RECENT_MAX = 5;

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

    const toInput = createSearchInput({
        kind: 'to',
        placeholder: t('navSearchHint'),
        icon: icons.msSearch(),
        onPick: (to) => navigate(routeHash(from, to)),
    });
    toInput.root.classList.add('nav-home-search');

    const fromName = el('b', null, '');
    const fromRow = el('div.nav-from-row');
    function showFromRow() {
        fromRow.replaceChildren(
            icons.msLocationOn(),
            el('span', null, `${t('navFromHint')}: `, fromName),
            el('button.nav-from-change', { type: 'button', onClick: editFrom }, t('navChange')),
        );
    }
    function editFrom() {
        const input = createSearchInput({
            kind: 'from',
            placeholder: t('navFromHint'),
            autofocus: true,
            onPick: (id, point) => {
                from = id;
                fromName.textContent = point?.displayName || id;
                showFromRow();
            },
        });
        fromRow.replaceChildren(input.root);
    }
    showFromRow();
    pointName(from).then(name => { fromName.textContent = name; });

    const lessonHost = el('div');
    const recent = readRecent();
    const buildingsHost = el('div');

    const screen = scaffold({
        topBar: topBar({ title: t('tabNavigator'), onBack: isTabRoot() ? null : back }),
        children: [
            el('div.nav-home-head', null, toInput.root, fromRow),
            lessonHost,
            recent.length ? el('h2.menu-section-title', null, t('navRecent')) : null,
            recent.length ? el('div.nav-recent', null, ...recent.map(r =>
                el('button.nav-recent-row', { type: 'button', onClick: () => navigate(routeHash(r.from, r.to)) },
                    el('span.nav-recent-ic', null, icons.msHistory()),
                    el('span.nav-recent-text', null, recentTitle(r), el('span', null, layerLabel(r.toLayer))),
                ))) : null,
            buildingsHost,
        ],
    });

    loadBuildings().then(list => {
        buildingsHost.replaceChildren(
            el('h2.menu-section-title', null, t('navBuildings')),
            el('div.nav-buildings', null, ...list.map(b =>
                el('button.nav-building', { type: 'button', onClick: () => navigate(`#/nav?building=${encodeURIComponent(b.id)}`) },
                    el('b', null, b.shortName), el('span', null, b.name)))),
        );
    }).catch(() => {});

    lessonForRoute().then(found => {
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
 * «Откуда → куда»: без точки отправления маршруты в одну цель из разных мест
 * выглядели одинаково. Записи до появления fromName дописывают имя по id.
 */
function recentTitle(r) {
    const fromName = el('span.nav-recent-from', null, r.fromName || '');
    if (!r.fromName) pointName(r.from).then(name => { fromName.textContent = name; });
    return el('b', null, fromName, ' → ', r.toName);
}

/** Имя точки для строки «Откуда»: id главного входа человеку ничего не скажет. */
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
