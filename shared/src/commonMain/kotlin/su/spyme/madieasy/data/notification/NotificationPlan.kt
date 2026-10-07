package su.spyme.madieasy.data.notification

import kotlinx.datetime.*
import su.spyme.madieasy.data.model.*

/** Уведомление о паре: что показать и когда. */
data class PlannedNotification(val title: String, val body: String, val triggerAtMillis: Long)

/**
 * Уведомления на сегодня и ближайшие 6 дней — дальше пользователь обновит
 * расписание или перезапустит приложение, и план посчитается заново.
 *
 * Тип недели считается для каждой даты: одним типом текущей недели со
 * следующего понедельника приходили пары не той недели. Праздники и
 * каникулы по учебному графику ([calendar]) пропускаются.
 */
fun planNotifications(
    schedule: WeekSchedule,
    currentWeekType: WeekType,
    weekCalendar: List<WeekCalendarEntry>,
    calendar: AcademicCalendar?,
    settings: NotificationSettings,
    now: Instant,
    tz: TimeZone,
): List<PlannedNotification> {
    if (!settings.firstLessonEnabled && !settings.afterGapEnabled) return emptyList()
    val today = now.toLocalDateTime(tz).date
    val nowMillis = now.toEpochMilliseconds()
    val out = mutableListOf<PlannedNotification>()

    fun add(date: LocalDate, minuteOfDay: Int, lesson: Lesson) {
        if (minuteOfDay < 0) return
        val at = LocalDateTime(date, LocalTime(minuteOfDay / 60, minuteOfDay % 60)).toInstant(tz).toEpochMilliseconds()
        if (at > nowMillis) out += PlannedNotification(lesson.subject, "${lesson.time} · ${lesson.room}", at)
    }

    for (dayOffset in 0..6) {
        val date = today.plus(dayOffset, DateTimeUnit.DAY)
        val dayName = DAY_NAMES.getOrNull(date.dayOfWeek.isoDayNumber - 1) ?: continue // воскресенье
        if (DayStatusResolver.resolve(date, calendar) != DayStatus.Regular) continue
        val weekType = weekTypeForDate(today, date, currentWeekType, weekCalendar)
        val lessons = schedule.days.find { it.dayOfWeek.lowercase().contains(dayName) }
            ?.lessons.orEmpty().filter { it.frequency.occursIn(weekType) }
        if (lessons.isEmpty()) continue

        if (settings.firstLessonEnabled) {
            startMinutes(lessons.first().time)?.let { add(date, it - settings.firstLessonMinutes, lessons.first()) }
        }
        if (settings.afterGapEnabled) {
            for (i in 1 until lessons.size) {
                val prevEnd = endMinutes(lessons[i - 1].time) ?: continue
                val curStart = startMinutes(lessons[i].time) ?: continue
                if (curStart - prevEnd >= 30) add(date, curStart - settings.afterGapMinutes, lessons[i])
            }
        }
    }
    return out
}

private val DAY_NAMES = listOf("понедельник", "вторник", "среда", "четверг", "пятница", "суббота")

private fun timeParts(time: String) = time.split("-", "–", "—").map { it.trim() }

private fun startMinutes(time: String): Int? = timeParts(time).firstOrNull()?.let(::toMinutes)

private fun endMinutes(time: String): Int? = timeParts(time).getOrNull(1)?.let(::toMinutes)

private fun toMinutes(t: String): Int? {
    val hm = t.split(":")
    if (hm.size != 2) return null
    val h = hm[0].trim().toIntOrNull() ?: return null
    val m = hm[1].trim().toIntOrNull() ?: return null
    return h * 60 + m
}
