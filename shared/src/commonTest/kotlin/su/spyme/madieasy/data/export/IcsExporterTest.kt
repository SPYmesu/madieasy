package su.spyme.madieasy.data.export

import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.plus
import su.spyme.madieasy.data.model.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class IcsExporterTest {

    // Теория кончается в пятницу 30 октября, праздник — среда 21 октября.
    private val calendar = AcademicCalendar(
        meta = CalendarMeta("3++", "Бакалавриат", "2026 - 2027", "Дневная", 2,
            LocalDate(2026, 9, 1), LocalDate(2027, 2, 1)),
        holidays = listOf(DateRange(LocalDate(2026, 10, 21), LocalDate(2026, 10, 21))),
        semesters = listOf(SemesterSchedule(1, listOf(
            AcademicActivity(LocalDate(2026, 9, 1), LocalDate(2026, 10, 30), ActivityType.THEORY, "Теория"),
        ))),
    )

    private fun lesson(time: String, subject: String, freq: Frequency) =
        Lesson(time, subject, LessonType.PRACTICE, freq, "617л", "Фурсов С.Б.")

    private val schedule = WeekSchedule(listOf(
        DaySchedule("Понедельник", listOf(
            lesson("08:15 - 09:45", "Каждую неделю", Frequency.WEEKLY),
            lesson("09:55 - 11:25", "Только числитель", Frequency.NUMERATOR),
        )),
        DaySchedule("Среда", listOf(
            lesson("08:15 - 09:45", "Основы проектирования и создания систем управления беспилотными транспортными средствами", Frequency.DENOMINATOR),
        )),
    ))

    private fun export(calendar: AcademicCalendar?) = IcsExporter.export(
        schedule, "2бИВТ1", today = LocalDate(2026, 10, 7), currentWeekType = WeekType.DENOMINATOR,
        weekCalendar = emptyList(), calendar = calendar, stamp = Instant.parse("2026-10-07T09:00:00Z"),
    )

    private fun starts(ics: String, subject: String) = ics.split("BEGIN:VEVENT").drop(1)
        .filter { it.replace("\r\n ", "").contains("SUMMARY:$subject") }
        .map { Regex("DTSTART;TZID=Europe/Moscow:(\\d{8})").find(it)!!.groupValues[1] }

    @Test
    fun pairsGoOnlyInTheirWeeksUntilTheoryEnds() {
        val ics = export(calendar)
        // 7 октября — знаменатель: с него теория идёт до 30 октября.
        assertEquals(listOf("20261012", "20261019", "20261026"), starts(ics, "Каждую неделю"))
        assertEquals(listOf("20261012", "20261026"), starts(ics, "Только числитель"))
        // Среды знаменателя — 7 и 21 октября, но 21-го праздник.
        assertEquals(listOf("20261007"), starts(ics, "Основы проектирования"))
    }

    @Test
    fun withoutCalendarGoesToEndOfHalfYear() {
        val ics = export(null)
        assertEquals("20261228", starts(ics, "Каждую неделю").last())
    }

    @Test
    fun exportEndIsNeverBeforeToday() {
        var day = LocalDate(2026, 1, 1)
        while (day.year == 2026) {
            assertTrue(IcsExporter.exportEnd(day, null) >= day, "день $day")
            day = day.plus(1, DateTimeUnit.DAY)
        }
    }

    @Test
    fun withoutCalendarInJuneStillExportsLessons() {
        val ics = IcsExporter.export(
            schedule, "2бИВТ1", today = LocalDate(2026, 6, 15), currentWeekType = WeekType.NUMERATOR,
            weekCalendar = emptyList(), calendar = null, stamp = Instant.parse("2026-06-15T09:00:00Z"),
        )
        assertEquals("20260615", starts(ics, "Каждую неделю").first())
    }

    @Test
    fun fileFollowsRfc5545() {
        val ics = export(calendar)
        assertTrue(ics.endsWith("END:VCALENDAR\r\n"))
        val lines = ics.removeSuffix("\r\n").split("\r\n")
        assertTrue(lines.none { '\n' in it }, "строки только через CRLF")
        assertTrue(lines.all { it.encodeToByteArray().size <= 75 }, "строка длиннее 75 байт")
        val uids = lines.filter { it.startsWith("UID:") }
        assertEquals(uids.size, uids.toSet().size)
        assertEquals(6, uids.size)
    }

    @Test
    fun allDayActivityIsTransparentDateEvent() {
        val withSelfStudy = WeekSchedule(listOf(
            DaySchedule("Четверг", emptyList(), listOf(AllDayActivity("День самостоятельной работы", Frequency.WEEKLY))),
        ))
        val ics = IcsExporter.export(
            withSelfStudy, "2бИВТ1", today = LocalDate(2026, 10, 7), currentWeekType = WeekType.DENOMINATOR,
            weekCalendar = emptyList(), calendar = calendar, stamp = Instant.parse("2026-10-07T09:00:00Z"),
        )
        val events = ics.split("BEGIN:VEVENT").drop(1)
        // Четверги до конца теории: 8, 15, 22 и 29 октября.
        assertEquals(4, events.size)
        assertTrue("DTSTART;VALUE=DATE:20261008\r\nDTEND;VALUE=DATE:20261009" in events[0], events[0])
        assertTrue(events.all { "TRANSP:TRANSPARENT" in it })
    }
}
