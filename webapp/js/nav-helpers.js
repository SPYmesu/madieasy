/**
 * Помощники для кнопки «как пройти» на карточках пар и экзаменов.
 * Зеркалит `ui/navigation/NavigationHelpers.kt` из мобильного приложения —
 * держать одинаковыми, оттуда же берутся значения по умолчанию.
 */
import { parseTimeRange } from './dateutil.js';
import { el, openSheet } from './components.js';
import { openLink } from './platform.js';
import { t } from './i18n.js';
import { navigate } from './router.js';
import { appState } from './main.js';
import { api } from './api.js';
import { icons } from './icons.js';

/** Главный вход ГК — дефолт `from`, когда предыдущей пары нет или она слишком давно. */
export const DEFAULT_NAV_FROM = 'main-entrance-glk';

/** Физкультура: кабинета в расписании нет, место студент выбирает сам. Зеркало `PeSheet.kt`. */
export const isPeLesson = (subject) => /физ\S*\s*культ|физвоспит/i.test(subject || '');
const PE_GYMS = [['peGymGlk', 'room-sports-hall-glk'], ['peGymLab', 'room-214-lab']];
const PE_STADIUMS = [['peStadiumOktyabr', 55.792375, 37.449682], ['peStadiumGeraklion', 55.838914, 37.459402]];
export const mapLinks = (lat, lon) => [
    ['mapYandex', `https://yandex.ru/maps/?rtext=~${lat},${lon}&rtt=mt`],
    ['map2gis', `https://2gis.ru/geo/${lon},${lat}`],
    ['mapGoogle', `https://www.google.com/maps/dir/?api=1&destination=${lat},${lon}`],
];

/** Плашка «Как пройти» у пары физкультуры: спортзалы – маршрутом, стадионы – ссылкой на карты. */
export function peBadge(from) {
    const badge = el('button.lesson-room.lesson-room-nav', { type: 'button', title: t('navHowToGet') }, icons.icFootprints(), t('navHowToGet'));
    badge.addEventListener('click', (e) => { e.stopPropagation(); openPeSheet(from); });
    return badge;
}

function openPeSheet(from) {
    const sheet = el('div.bottom-sheet.nav-places-sheet');
    const close = openSheet(sheet);
    const gyms = appState.navAvailable.get() ? PE_GYMS.map(([key, id]) =>
        el('button.nav-recent-row', {
            type: 'button',
            onClick: () => { close(); navigate(`#/nav?from=${encodeURIComponent(from || DEFAULT_NAV_FROM)}&to=${id}&src=schedule`); },
        }, el('span.nav-recent-ic', null, icons.icFootprints()), el('span.nav-recent-text', null, el('b', null, t(key))))) : [];
    const stadiums = PE_STADIUMS.map(([key, lat, lon]) => el('div.nav-recent-row', null,
        el('span.nav-recent-ic', null, icons.msLocationOn()),
        el('span.nav-recent-text', null, el('b', null, t(key)),
            el('span.pe-map-links', null, ...mapLinks(lat, lon).map(([label, url]) =>
                el('button.btn.btn-secondary', { type: 'button', onClick: () => openLink(url) }, t(label)))))));
    sheet.append(el('div.bottom-sheet-handle'), el('div.lesson-sheet-subject', null, t('peWhere')),
        el('div.nav-recent', null, ...gyms, ...stadiums));
}

/** Свыше этого разрыва (в минутах) кабинет предыдущей пары перестаёт быть «откуда я иду». */
export const NAV_PREV_LESSON_MAX_GAP_MIN = 30;

/**
 * Плашка кабинета. При доступной навигации — со стрелкой «как пройти» до
 * первого кабинета из строки. Без `from` навигация откроется с пустой
 * точкой «откуда» — её выберет пользователь. Зеркало `RoomBadge.kt`.
 */
export function roomBadge(room, from = null) {
    const badge = el('span.lesson-room', null, room);
    const to = appState.navAvailable.get() ? firstRoomToken(room) : null;
    if (!to) return badge;
    const query = (from ? `from=${encodeURIComponent(from)}&` : '') + `to=${encodeURIComponent(to)}&src=schedule`;
    // Стрелку ставим, только когда сервер подтвердил кабинет на схемах:
    // известный рисуется сразу, остальные — когда придёт ответ.
    whenRoutable(to, () => {
        badge.classList.add('lesson-room-nav');
        badge.setAttribute('role', 'button');
        badge.setAttribute('aria-label', t('navHowToGet'));
        badge.title = t('navHowToGet');
        badge.replaceChildren(icons.icFootprints(), room);
        badge.addEventListener('click', (e) => {
            e.stopPropagation();
            navigate(`#/nav?${query}`);
        });
    });
    return badge;
}

// Есть ли кабинет на схемах — зеркало AppDependencies.navRooms. Плашки
// спрашивают по одной, а на сервер уходит пачка за короткое окно.
const knownRooms = new Map();   // кабинет → true/false
const waiting = new Map();      // кабинет → колбэки, ждущие ответа
let flushTimer = 0;

/** Зовёт `onRoutable`, если кабинет `room` есть на схемах (сразу или когда ответит сервер). */
export function whenRoutable(room, onRoutable) {
    if (knownRooms.has(room)) {
        if (knownRooms.get(room)) onRoutable();
        return;
    }
    if (!waiting.has(room)) waiting.set(room, []);
    waiting.get(room).push(onRoutable);
    if (!flushTimer) flushTimer = setTimeout(flushRooms, 50);
}

async function flushRooms() {
    flushTimer = 0;
    const batch = new Map(waiting);
    waiting.clear();
    const answer = await api.navigation.known([...batch.keys()]).catch(() => null);
    // Не ответил — кабинеты не запоминаем: спросим при следующей отрисовке.
    if (!Array.isArray(answer)) return;
    const known = new Set(answer);
    for (const [room, callbacks] of batch) {
        knownRooms.set(room, known.has(room));
        if (known.has(room)) callbacks.forEach(cb => cb());
    }
}

/** Берёт первый кабинет из строки вида "403л, 405л" или "242; 244". */
export function firstRoomToken(raw) {
    const token = String(raw || '').split(/[,;]/)[0].trim();
    return token || null;
}

/**
 * Возвращает строку для подстановки в `from` кнопки «Как пройти»:
 * кабинет предыдущей пары, если она была недавно, в ней указан кабинет
 * и он не тот же, что у текущей; иначе — главный вход.
 */
export function pickNavFrom(previousLesson, currentLesson) {
    const curRange = parseTimeRange(currentLesson.time);
    if (!curRange) return DEFAULT_NAV_FROM;
    return navFromPrevious(previousLesson, curRange.start, currentLesson.room);
}

/**
 * `from` для своего события дня, начинающегося в `startMin`: по тем же
 * правилам, что у пары, от последней пары, закончившейся до него.
 */
export function pickNavFromForEvent(startMin, room, dayLessons) {
    if (startMin == null) return DEFAULT_NAV_FROM;
    const prev = [...dayLessons].reverse().find(l => {
        const r = parseTimeRange(l.time);
        return r && r.end <= startMin;
    });
    return navFromPrevious(prev, startMin, room);
}

function navFromPrevious(previousLesson, startMin, room) {
    if (!previousLesson?.room) return DEFAULT_NAV_FROM;
    const prevRange = parseTimeRange(previousLesson.time);
    if (!prevRange) return DEFAULT_NAV_FROM;
    if (startMin - prevRange.end > NAV_PREV_LESSON_MAX_GAP_MIN) return DEFAULT_NAV_FROM;
    const prevRoom = firstRoomToken(previousLesson.room);
    // Пара в том же кабинете: маршрут «из 534 в 534» навигация не строит.
    if (!prevRoom || prevRoom.toLowerCase() === (firstRoomToken(room) || '').toLowerCase()) {
        return DEFAULT_NAV_FROM;
    }
    return prevRoom;
}
