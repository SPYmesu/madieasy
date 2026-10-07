package su.spyme.madieasy.ui.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import su.spyme.madieasy.data.model.Lesson
import su.spyme.madieasy.di.AppDependencies

/**
 * Куда вести «как пройти» для строки кабинета — первый кабинет из неё, если
 * он есть на схемах; иначе `null`. Без этой проверки стрелка стояла и у
 * кабинетов, до которых маршрут не строится.
 */
@Composable
fun routableRoom(room: String?): String? {
    val target = firstRoomToken(room) ?: return null
    val known by AppDependencies.navRooms.collectAsState()
    LaunchedEffect(target) { AppDependencies.requestNavRoom(target) }
    return target.takeIf { known[it] == true }
}

/**
 * Главный вход ГК — дефолт `from`, когда предыдущей пары нет или
 * она слишком давно. Совпадает с поведением webapp-зеркала и с
 * AliasResolver на сервере.
 */
const val DEFAULT_NAV_FROM: String = "main-entrance-glk"

/**
 * Свыше этого разрыва (в минутах) кабинет предыдущей пары перестаёт
 * считаться актуальной точкой отправления.
 */
const val NAV_PREV_LESSON_MAX_GAP_MIN: Int = 30

/**
 * Возвращает первый кабинет из строки вида "403л, 405л" или "242; 244".
 * `null`, если строка пустая или содержит только разделители.
 */
fun firstRoomToken(raw: String?): String? {
    if (raw.isNullOrBlank()) return null
    val token = raw.split(',', ';').firstOrNull()?.trim()
    return token?.takeIf { it.isNotEmpty() }
}

/**
 * Подбирает `from` для кнопки «Как пройти» на карточке пары:
 * кабинет предыдущей пары, если она закончилась недавно (≤ 30 мин назад),
 * в ней указан кабинет и он не тот же, что у текущей. Иначе — главный вход.
 */
fun pickNavFromForLesson(currentLesson: Lesson, dayLessons: List<Lesson>, index: Int = -1): String {
    // Индекс приходит от вызывающего (список рисуется через forEachIndexed):
    // indexOf у data-класса вернул бы первую структурно равную пару, и при
    // двух одинаковых парах в дне «откуда» бралось бы от чужой.
    val idx = if (index >= 0) index else dayLessons.indexOf(currentLesson)
    if (idx <= 0) return DEFAULT_NAV_FROM
    val prev = dayLessons[idx - 1]
    val prevRange = parseTimeRange(prev.time) ?: return DEFAULT_NAV_FROM
    val curRange = parseTimeRange(currentLesson.time) ?: return DEFAULT_NAV_FROM
    if (curRange.first - prevRange.second > NAV_PREV_LESSON_MAX_GAP_MIN) return DEFAULT_NAV_FROM
    val prevRoom = firstRoomToken(prev.room) ?: return DEFAULT_NAV_FROM
    // Пара в том же кабинете: маршрут «из 534 в 534» навигация не строит.
    if (prevRoom.equals(firstRoomToken(currentLesson.room), ignoreCase = true)) return DEFAULT_NAV_FROM
    return prevRoom
}

/**
 * Парсит строку времени пары `"08:30 - 10:05"` (могут встречаться
 * нестандартные пробелы и дефисы) в пару минут от начала суток
 * `(startMinutes, endMinutes)`. `null` если не разобралось.
 */
internal fun parseTimeRange(s: String): Pair<Int, Int>? {
    val parts = s.split('-', '–', '—').map { it.trim() }
    if (parts.size != 2) return null
    val start = parseHm(parts[0]) ?: return null
    val end = parseHm(parts[1]) ?: return null
    return start to end
}

private fun parseHm(raw: String): Int? {
    val hm = raw.split(':')
    if (hm.size != 2) return null
    val h = hm[0].trim().toIntOrNull() ?: return null
    val m = hm[1].trim().toIntOrNull() ?: return null
    if (h !in 0..23 || m !in 0..59) return null
    return h * 60 + m
}
