package su.spyme.madieasy.data.export

import kotlinx.datetime.*
import su.spyme.madieasy.data.model.DaySchedule
import su.spyme.madieasy.data.model.Lesson
import su.spyme.madieasy.data.model.WeekSchedule

object IcsExporter {

    /**
     * Собирает содержимое ICS-календаря для одной недели занятий,
     * начиная с [weekStart] (понедельник). Можно положить в файл .ics
     * и импортировать в Google Calendar / Apple Calendar.
     */
    fun export(
        schedule: WeekSchedule,
        weekStart: LocalDate,
        groupName: String
    ): String {
        val sb = StringBuilder()
        sb.appendLine("BEGIN:VCALENDAR")
        sb.appendLine("VERSION:2.0")
        sb.appendLine("PRODID:-//MadiEasy//Schedule//EN")
        sb.appendLine("CALSCALE:GREGORIAN")
        sb.appendLine("X-WR-CALNAME:$groupName")

        val dayMap = mapOf(
            "понедельник" to 0, "вторник" to 1, "среда" to 2,
            "четверг" to 3, "пятница" to 4, "суббота" to 5
        )

        for (day in schedule.days) {
            val dayOffset = dayMap.entries.firstOrNull {
                day.dayOfWeek.lowercase().contains(it.key)
            }?.value ?: continue

            val date = weekStart.plus(dayOffset, DateTimeUnit.DAY)

            for (lesson in day.lessons) {
                val timeRange = parseTime(lesson.time) ?: continue
                val dtStart = LocalDateTime(date, LocalTime(timeRange.first / 60, timeRange.first % 60))
                val dtEnd = LocalDateTime(date, LocalTime(timeRange.second / 60, timeRange.second % 60))

                sb.appendLine("BEGIN:VEVENT")
                sb.appendLine("DTSTART:${formatIcsDateTime(dtStart)}")
                sb.appendLine("DTEND:${formatIcsDateTime(dtEnd)}")
                sb.appendLine("SUMMARY:${escape(lesson.subject)}")
                val desc = buildString {
                    if (lesson.teacher.isNotEmpty()) append("Преподаватель: ${lesson.teacher}\\n")
                    if (lesson.room.isNotEmpty()) append("Аудитория: ${lesson.room}")
                }
                if (desc.isNotEmpty()) sb.appendLine("DESCRIPTION:$desc")
                if (lesson.room.isNotEmpty()) sb.appendLine("LOCATION:${escape(lesson.room)}")
                sb.appendLine("END:VEVENT")
            }
        }

        sb.appendLine("END:VCALENDAR")
        return sb.toString()
    }

    private fun parseTime(timeStr: String): Pair<Int, Int>? {
        val parts = timeStr.split("-", "–", "—").map { it.trim() }
        if (parts.size != 2) return null
        fun toMin(t: String): Int? {
            val hm = t.split(":")
            if (hm.size != 2) return null
            return (hm[0].trim().toIntOrNull() ?: return null) * 60 +
                (hm[1].trim().toIntOrNull() ?: return null)
        }
        val s = toMin(parts[0]) ?: return null
        val e = toMin(parts[1]) ?: return null
        return s to e
    }

    private fun formatIcsDateTime(dt: LocalDateTime): String {
        val d = "${dt.year}${dt.monthNumber.pad()}${dt.dayOfMonth.pad()}"
        val t = "${dt.hour.pad()}${dt.minute.pad()}00"
        return "${d}T${t}"
    }

    private fun Int.pad() = toString().padStart(2, '0')

    private fun escape(s: String) = s.replace(",", "\\,").replace(";", "\\;").replace("\n", "\\n")
}
