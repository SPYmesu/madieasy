package su.spyme.madieasy.data.notification

import kotlinx.datetime.*
import su.spyme.madieasy.cancelAllNotifications
import su.spyme.madieasy.data.model.*
import su.spyme.madieasy.scheduleNotification

object NotificationPlanner {

    fun reschedule(
        schedule: WeekSchedule?,
        weekType: WeekType,
        settings: NotificationSettings,
        group: Group?
    ) {
        cancelAllNotifications()
        if (schedule == null || group == null) return
        if (!settings.firstLessonEnabled && !settings.afterGapEnabled) return

        val now = Clock.System.now()
        val tz = TimeZone.currentSystemDefault()
        val today = now.toLocalDateTime(tz).date

        // Планируем уведомления на сегодня и ближайшие 6 дней —
        // дальше пользователь либо обновит расписание, либо перезапустит
        // приложение, и мы посчитаем заново.
        var notifId = 1000
        for (dayOffset in 0..6) {
            val date = today.plus(dayOffset, DateTimeUnit.DAY)
            val dayIndex = date.dayOfWeek.isoDayNumber - 1 // 0=пн..6=вс
            if (dayIndex >= 6) continue // воскресенье — выходной

            val dayNames = listOf("понедельник", "вторник", "среда", "четверг", "пятница", "суббота")
            val daySchedule = schedule.days.find { it.dayOfWeek.lowercase().contains(dayNames[dayIndex]) }
                ?: continue

            val lessons = daySchedule.lessons.filter { shouldShow(it, weekType) }
            if (lessons.isEmpty()) continue

            // Уведомление перед первой парой дня.
            if (settings.firstLessonEnabled) {
                val firstLesson = lessons.first()
                val startMinutes = parseStartMinutes(firstLesson.time) ?: continue
                val triggerMinutes = startMinutes - settings.firstLessonMinutes
                if (triggerMinutes >= 0) {
                    val triggerMillis = dateTimeToMillis(date, triggerMinutes, tz)
                    if (triggerMillis > now.toEpochMilliseconds()) {
                        scheduleNotification(
                            id = notifId++,
                            title = firstLesson.subject,
                            body = "${firstLesson.time} · ${firstLesson.room}",
                            triggerAtMillis = triggerMillis
                        )
                    }
                }
            }

            // Уведомления после окна
            if (settings.afterGapEnabled && lessons.size > 1) {
                for (i in 1 until lessons.size) {
                    val prevEnd = parseEndMinutes(lessons[i - 1].time) ?: continue
                    val curStart = parseStartMinutes(lessons[i].time) ?: continue
                    val gap = curStart - prevEnd
                    if (gap >= 30) {
                        val triggerMinutes = curStart - settings.afterGapMinutes
                        val triggerMillis = dateTimeToMillis(date, triggerMinutes, tz)
                        if (triggerMillis > now.toEpochMilliseconds()) {
                            scheduleNotification(
                                id = notifId++,
                                title = lessons[i].subject,
                                body = "${lessons[i].time} · ${lessons[i].room}",
                                triggerAtMillis = triggerMillis
                            )
                        }
                    }
                }
            }
        }
    }

    private fun shouldShow(lesson: Lesson, weekType: WeekType): Boolean = when (lesson.frequency) {
        Frequency.WEEKLY -> true
        Frequency.NUMERATOR, Frequency.NUMERATOR_MONTHLY ->
            weekType == WeekType.NUMERATOR || weekType == WeekType.UNKNOWN
        Frequency.DENOMINATOR, Frequency.DENOMINATOR_MONTHLY ->
            weekType == WeekType.DENOMINATOR || weekType == WeekType.UNKNOWN
        Frequency.OTHER -> true
    }

    private fun parseStartMinutes(time: String): Int? {
        val parts = time.split("-", "–", "—").map { it.trim() }
        if (parts.isEmpty()) return null
        return toMinutes(parts[0])
    }

    private fun parseEndMinutes(time: String): Int? {
        val parts = time.split("-", "–", "—").map { it.trim() }
        if (parts.size < 2) return null
        return toMinutes(parts[1])
    }

    private fun toMinutes(t: String): Int? {
        val hm = t.split(":")
        if (hm.size != 2) return null
        val h = hm[0].trim().toIntOrNull() ?: return null
        val m = hm[1].trim().toIntOrNull() ?: return null
        return h * 60 + m
    }

    private fun dateTimeToMillis(date: LocalDate, minuteOfDay: Int, tz: TimeZone): Long {
        val dt = LocalDateTime(date.year, date.monthNumber, date.dayOfMonth, minuteOfDay / 60, minuteOfDay % 60)
        return dt.toInstant(tz).toEpochMilliseconds()
    }
}
