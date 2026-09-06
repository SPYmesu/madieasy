/**
 * Помощники для кнопки «как пройти» на карточках пар и экзаменов.
 * Зеркалит `ui/navigation/NavigationHelpers.kt` из мобильного приложения —
 * держать одинаковыми, оттуда же берутся значения по умолчанию.
 */
import { parseTimeRange } from './dateutil.js';

/** Главный вход ГК — дефолт `from`, когда предыдущей пары нет или она слишком давно. */
export const DEFAULT_NAV_FROM = 'main-entrance-glk';

/** Свыше этого разрыва (в минутах) кабинет предыдущей пары перестаёт быть «откуда я иду». */
export const NAV_PREV_LESSON_MAX_GAP_MIN = 30;

/** Берёт первый кабинет из строки вида "403л, 405л" или "242; 244". */
export function firstRoomToken(raw) {
    const token = String(raw || '').split(/[,;]/)[0].trim();
    return token || null;
}

/**
 * Возвращает строку для подстановки в `from` кнопки «Как пройти»:
 * кабинет предыдущей пары, если она была недавно и в ней указан
 * кабинет; иначе — главный вход.
 */
export function pickNavFrom(previousLesson, currentLesson) {
    if (!previousLesson?.room) return DEFAULT_NAV_FROM;
    const prevRange = parseTimeRange(previousLesson.time);
    const curRange = parseTimeRange(currentLesson.time);
    if (!prevRange || !curRange) return DEFAULT_NAV_FROM;
    if (curRange.start - prevRange.end > NAV_PREV_LESSON_MAX_GAP_MIN) return DEFAULT_NAV_FROM;
    return firstRoomToken(previousLesson.room) || DEFAULT_NAV_FROM;
}
