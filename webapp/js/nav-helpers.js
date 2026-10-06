/**
 * Помощники для кнопки «как пройти» на карточках пар и экзаменов.
 * Зеркалит `ui/navigation/NavigationHelpers.kt` из мобильного приложения —
 * держать одинаковыми, оттуда же берутся значения по умолчанию.
 */
import { parseTimeRange } from './dateutil.js';
import { el } from './components.js';
import { t } from './i18n.js';
import { navigate } from './router.js';
import { appState } from './main.js';

/** Главный вход ГК — дефолт `from`, когда предыдущей пары нет или она слишком давно. */
export const DEFAULT_NAV_FROM = 'main-entrance-glk';

/** Свыше этого разрыва (в минутах) кабинет предыдущей пары перестаёт быть «откуда я иду». */
export const NAV_PREV_LESSON_MAX_GAP_MIN = 30;

/**
 * Плашка кабинета. При доступной навигации — со стрелкой «как пройти» до
 * первого кабинета из строки. Без `from` навигация откроется с пустой
 * точкой «откуда» — её выберет пользователь. Зеркало `RoomBadge.kt`.
 */
export function roomBadge(room, from = null) {
    const to = appState.navAvailable.get() ? firstRoomToken(room) : null;
    if (!to) return el('span.lesson-room', null, room);
    const query = (from ? `from=${encodeURIComponent(from)}&` : '') + `to=${encodeURIComponent(to)}`;
    return el('span.lesson-room.lesson-room-nav', {
        role: 'button',
        'aria-label': t('navHowToGet'),
        title: t('navHowToGet'),
        onClick: (e) => {
            e.stopPropagation();
            navigate(`#/nav?${query}`);
        },
    }, `${room}  →`);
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
    if (!previousLesson?.room) return DEFAULT_NAV_FROM;
    const prevRange = parseTimeRange(previousLesson.time);
    const curRange = parseTimeRange(currentLesson.time);
    if (!prevRange || !curRange) return DEFAULT_NAV_FROM;
    if (curRange.start - prevRange.end > NAV_PREV_LESSON_MAX_GAP_MIN) return DEFAULT_NAV_FROM;
    const prevRoom = firstRoomToken(previousLesson.room);
    // Пара в том же кабинете: маршрут «из 534 в 534» навигация не строит.
    if (!prevRoom || prevRoom.toLowerCase() === (firstRoomToken(currentLesson.room) || '').toLowerCase()) {
        return DEFAULT_NAV_FROM;
    }
    return prevRoom;
}
