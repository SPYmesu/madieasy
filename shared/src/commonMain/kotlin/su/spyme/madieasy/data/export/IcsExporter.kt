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
import su.spyme.madieasy.data.model.allDayOn
import su.spyme.madieasy.data.model.lessonMinutes
import su.spyme.madieasy.data.model.lessonsOn
import su.spyme.madieasy.data.model.weekTypeForDate

/**
 * ICS-календарь с парами от сегодняшнего дня до конца теоретических занятий.
 * Каждая пара — отдельное событие в свой день: числитель и знаменатель
 * попадают только в свои недели, праздники и каникулы по учебному графику
 * пропускаются. Файл импортируют в Google Calendar / Apple Calendar.
 */
object IcsExporter {

    /** Конец теоретических занятий по учебному графику — ближайший, ещё не прошедший. */
    fun theoryEnd(today: LocalDate, calendar: AcademicCalendar?): LocalDate? =
        calendar?.semesters.orEmpty().flatMap { it.activities }
            .filter { it.type == ActivityType.THEORY && (it.end ?: return@filter false) >= today }
            .minByOrNull { it.start }?.end

    /**
     * До какого дня выгружаем: конец теории, а без учебного графика — конец
     * календарного полугодия (30 июня или 31 декабря), не раньше [today].
     * Если сегодня идёт семестр без интервалов, теория следующего семестра
     * не продлевает выгрузку: она кончается за день до его начала, но не позже
     * полугодия – в январе сессия, а не пары.
     */
    fun exportEnd(today: LocalDate, calendar: AcademicCalendar?): LocalDate {
        if (calendar != null && DayStatusResolver.inSemesterWithoutRanges(today, calendar)) {
            val nextStart = DayStatusResolver.semesterStarts(calendar).firstOrNull { it > today }
            val theory = calendar.semesters.flatMap { it.activities }
                .filter { it.type == ActivityType.THEORY && (it.end ?: return@filter false) >= today }
                .minByOrNull { it.start }
            if (nextStart != null && (theory == null || theory.start >= nextStart)) {
                return minOf(nextStart.minus(1, DateTimeUnit.DAY), halfYearEnd(today))
            }
        }
        return theoryEnd(today, calendar) ?: halfYearEnd(today)
    }

    private fun halfYearEnd(today: LocalDate): LocalDate =
        if (today.monthNumber >= 7) LocalDate(today.year, 12, 31) else LocalDate(today.year, 6, 30)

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
            if (DayStatusResolver.resolve(date, calendar) == DayStatus.Regular) {
                val weekType = weekTypeForDate(today, date, currentWeekType, weekCalendar)
                // «День самостоятельной работы» и т. п. — событие на весь день,
                // прозрачное: оно не занимает время и не мешает парам.
                schedule.allDayOn(date, weekType).forEachIndexed { index, activity ->
                    val day = formatDateTime(LocalDateTime(date, LocalTime(0, 0))).substring(0, 8)
                    val next = formatDateTime(LocalDateTime(date.plus(1, DateTimeUnit.DAY), LocalTime(0, 0))).substring(0, 8)
                    lines += "BEGIN:VEVENT"
                    lines += "UID:$day-allday-$index-$uidGroup@madieasy.spyme.su"
                    lines += "DTSTAMP:$dtStamp"
                    lines += "DTSTART;VALUE=DATE:$day"
                    lines += "DTEND;VALUE=DATE:$next"
                    lines += "SUMMARY:${escape(activity.title)}"
                    lines += "TRANSP:TRANSPARENT"
                    lines += "END:VEVENT"
                }
                val sameStart = mutableMapOf<Int, Int>()
                schedule.lessonsOn(date, weekType).forEach { lesson ->
                    val (from, to) = lessonMinutes(lesson.time) ?: return@forEach
                    // Индекс считается только среди пар с тем же началом: удаление
                    // более ранней пары не меняет UID следующих. До 1.1.3 включительно индекс шёл по всему дню,
                    // и повторный импорт поверх такого файла даст дубли – разрыв принят осознанно.
                    val index = sameStart[from] ?: 0
                    sameStart[from] = index + 1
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
                    // UID постоянный для дня, времени и номера среди пар с тем же
                    // началом: повторный импорт обновляет события, а не дублирует их.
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

    private fun formatDateTime(dt: LocalDateTime): String =
        "${dt.year}${dt.monthNumber.pad()}${dt.dayOfMonth.pad()}T${dt.hour.pad()}${dt.minute.pad()}00"

    private fun Int.pad() = toString().padStart(2, '0')

    private fun escape(s: String) = s
        .replace("\\", "\\\\")
        .replace(",", "\\,")
        .replace(";", "\\;")
        .replace("\r\n", "\\n")
        .replace("\n", "\\n")
        // Одиночный CR часть парсеров считает концом строки — это подмешанное свойство.
        .replace("\r", "\\n")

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
