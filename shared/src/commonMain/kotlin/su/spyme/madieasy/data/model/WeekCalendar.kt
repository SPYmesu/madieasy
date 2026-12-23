package su.spyme.madieasy.data.model

import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.isoDayNumber
import kotlinx.datetime.minus
import kotlinx.serialization.Serializable

@Serializable
data class WeekCalendarEntry(
    val startDay: Int,
    val startMonth: Int,
    val endDay: Int,
    val endMonth: Int,
    val type: WeekType
)

/**
 * Считает тип недели «руками», когда ни endpoint, ни календарь не
 * помогли. Якорь — 1 сентября, считается неделей 1 (числитель).
 * Дальше отсчитываем целые недели (от понедельника) до нужной
 * даты и смотрим чётность. Это лучше, чем разом показать и
 * числитель, и знаменатель.
 */
fun fallbackWeekType(date: LocalDate): WeekType =
    LocalDate(if (date.monthNumber >= 9) date.year else date.year - 1, 9, 1)
        .let { weekTypeForDate(it, date, WeekType.NUMERATOR) }

/**
 * Определяет тип недели (числитель/знаменатель) для конкретной даты.
 * Если есть [weekCalendar] от МАДИ — берём точное значение из него.
 * Если нет — считаем «руками», чередуя от [currentWeekType] по
 * понедельникам.
 */
fun weekTypeForDate(
    today: LocalDate,
    date: LocalDate,
    currentWeekType: WeekType,
    weekCalendar: List<WeekCalendarEntry> = emptyList()
): WeekType {
    // Сначала пытаемся точно по календарю МАДИ.
    for (entry in weekCalendar) {
        if (dateInCalendarEntry(date.dayOfMonth, date.monthNumber, entry)) return entry.type
    }
    // Не получилось — чередуем по понедельникам.
    if (currentWeekType == WeekType.UNKNOWN) return WeekType.UNKNOWN
    val todayMonday = today.minus(today.dayOfWeek.isoDayNumber - 1, DateTimeUnit.DAY)
    val dateMonday = date.minus(date.dayOfWeek.isoDayNumber - 1, DateTimeUnit.DAY)
    val weeksDiff = (dateMonday.toEpochDays() - todayMonday.toEpochDays()) / 7
    return if (weeksDiff % 2 == 0) currentWeekType
    else when (currentWeekType) {
        WeekType.NUMERATOR -> WeekType.DENOMINATOR
        WeekType.DENOMINATOR -> WeekType.NUMERATOR
        WeekType.UNKNOWN -> WeekType.UNKNOWN
    }
}

private fun dateInCalendarEntry(day: Int, month: Int, e: WeekCalendarEntry): Boolean {
    // Интервал внутри одного месяца.
    if (e.startMonth == e.endMonth) {
        return month == e.startMonth && day in e.startDay..e.endDay
    }
    // Интервал на стыке двух месяцев (например, 29.09 — 04.10).
    return (month == e.startMonth && day >= e.startDay) ||
        (month == e.endMonth && day <= e.endDay)
}
