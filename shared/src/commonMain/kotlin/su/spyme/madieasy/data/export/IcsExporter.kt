package su.spyme.madieasy.data.export

import kotlinx.datetime.*
import su.spyme.madieasy.data.model.AcademicCalendar
import su.spyme.madieasy.data.model.ActivityType
import su.spyme.madieasy.data.model.DayStatus
import su.spyme.madieasy.data.model.DayStatusResolver
import su.spyme.madieasy.data.model.Frequency
import su.spyme.madieasy.data.model.WeekCalendarEntry
import su.spyme.madieasy.data.model.WeekSchedule
import su.spyme.madieasy.data.model.WeekType
import su.spyme.madieasy.data.model.occursIn
import su.spyme.madieasy.data.model.weekTypeForDate

/**
 * ICS-календарь с парами от сегодняшнего дня до конца теоретических занятий.
 * Каждая пара — отдельное событие в свой день: числитель и знаменатель
 * попадают только в свои недели, праздники и каникулы по учебному графику
 * пропускаются. Файл импортируют в Google Calendar / Apple Calendar.
 */
object IcsExporter {

    private val DAY_NAMES = listOf("понедельник", "вторник", "среда", "четверг", "пятница", "суббота")

    /** Конец теоретических занятий по учебному графику — ближайший, ещё не прошедший. */
    fun theoryEnd(today: LocalDate, calendar: AcademicCalendar?): LocalDate? =
        calendar?.semesters.orEmpty().flatMap { it.activities }
            .filter { it.type == ActivityType.THEORY && (it.end ?: return@filter false) >= today }
            .minByOrNull { it.start }?.end

    /** До какого дня выгружаем: конец теории, а без учебного графика — конец полугодия. */
    fun exportEnd(today: LocalDate, calendar: AcademicCalendar?): LocalDate =
        theoryEnd(today, calendar)
            ?: if (today.monthNumber >= 7) LocalDate(today.year, 12, 31) else LocalDate(today.year, 5, 31)

    fun export(
        schedule: WeekSchedule,
        groupName: String,
        today: LocalDate,
        currentWeekType: WeekType,
        weekCalendar: List<WeekCalendarEntry>,
        calendar: AcademicCalendar?,
        stamp: Instant,
    ): String {
        val lines = mutableListOf(
            "BEGIN:VCALENDAR",
            "VERSION:2.0",
            "PRODID:-//MadiEasy//Schedule//RU",
            "CALSCALE:GREGORIAN",
            "METHOD:PUBLISH",
            "X-WR-CALNAME:${escape(groupName)}",
            "X-WR-TIMEZONE:$TZ",
            // Пары идут по Москве. Без часового пояса время «плавающее», и у
            // студента из другого пояса пары съехали бы на разницу часов.
            "BEGIN:VTIMEZONE",
            "TZID:$TZ",
            "BEGIN:STANDARD",
            "DTSTART:19700101T000000",
            "TZOFFSETFROM:+0300",
            "TZOFFSETTO:+0300",
            "TZNAME:MSK",
            "END:STANDARD",
            "END:VTIMEZONE",
        )
        val dtStamp = stamp.toLocalDateTime(TimeZone.UTC).let { formatDateTime(it) + "Z" }
        val uidGroup = groupName.filter { it.isLetterOrDigit() }

        val end = exportEnd(today, calendar)
        var date = today
        while (date <= end) {
            val dayName = DAY_NAMES.getOrNull(date.dayOfWeek.isoDayNumber - 1)
            if (dayName != null && DayStatusResolver.resolve(date, calendar) == DayStatus.Regular) {
                val weekType = weekTypeForDate(today, date, currentWeekType, weekCalendar)
                val lessons = schedule.days.find { it.dayOfWeek.lowercase().contains(dayName) }
                    ?.lessons.orEmpty().filter { it.frequency.occursIn(weekType) }
                lessons.forEachIndexed { index, lesson ->
                    val (from, to) = parseTime(lesson.time) ?: return@forEachIndexed
                    val start = LocalDateTime(date, LocalTime(from / 60, from % 60))
                    val description = listOfNotNull(
                        lesson.teacher.takeIf { it.isNotEmpty() }?.let { "Преподаватель: $it" },
                        lesson.room.takeIf { it.isNotEmpty() }?.let { "Аудитория: $it" },
                        MONTHLY_NOTE.takeIf {
                            lesson.frequency == Frequency.NUMERATOR_MONTHLY ||
                                lesson.frequency == Frequency.DENOMINATOR_MONTHLY
                        },
                    ).joinToString("\n")
                    lines += "BEGIN:VEVENT"
                    // UID постоянный для дня, времени и места пары в дне: повторный
                    // импорт обновляет события, а не дублирует их.
                    lines += "UID:${formatDateTime(start)}-$index-$uidGroup@madieasy.spyme.su"
                    lines += "DTSTAMP:$dtStamp"
                    lines += "DTSTART;TZID=$TZ:${formatDateTime(start)}"
                    lines += "DTEND;TZID=$TZ:${formatDateTime(LocalDateTime(date, LocalTime(to / 60, to % 60)))}"
                    lines += "SUMMARY:${escape(lesson.subject)}"
                    if (lesson.room.isNotEmpty()) lines += "LOCATION:${escape(lesson.room)}"
                    if (description.isNotEmpty()) lines += "DESCRIPTION:${escape(description)}"
                    lines += "END:VEVENT"
                }
            }
            date = date.plus(1, DateTimeUnit.DAY)
        }
        lines += "END:VCALENDAR"
        // RFC 5545: строки через CRLF и не длиннее 75 байт.
        return lines.joinToString("") { fold(it) + "\r\n" }
    }

    private const val TZ = "Europe/Moscow"

    // В расписании МАДИ не сказано, в какую из недель месяца идёт такая пара.
    private const val MONTHLY_NOTE = "Раз в месяц: в календаре стоит во все свои недели, уточните дату"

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

    private fun formatDateTime(dt: LocalDateTime): String =
        "${dt.year}${dt.monthNumber.pad()}${dt.dayOfMonth.pad()}T${dt.hour.pad()}${dt.minute.pad()}00"

    private fun Int.pad() = toString().padStart(2, '0')

    private fun escape(s: String) = s
        .replace("\\", "\\\\")
        .replace(",", "\\,")
        .replace(";", "\\;")
        .replace("\n", "\\n")

    /** Режет строку на куски по 75 байт UTF-8, не разрывая символ. */
    internal fun fold(line: String): String {
        val sb = StringBuilder()
        var bytes = 0
        var i = 0
        while (i < line.length) {
            val c = line[i]
            val len = if (c.isHighSurrogate() && i + 1 < line.length) 2 else 1
            val size = when {
                len == 2 -> 4
                c.code < 0x80 -> 1
                c.code < 0x800 -> 2
                else -> 3
            }
            if (bytes + size > 75) {
                sb.append("\r\n ")
                bytes = 1
            }
            sb.append(line, i, i + len)
            bytes += size
            i += len
        }
        return sb.toString()
    }
}
