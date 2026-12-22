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
    fun fileFollowsRfc5545() {
        val ics = export(calendar)
        assertTrue(ics.endsWith("END:VCALENDAR\r\n"))
        val lines = ics.removeSuffix("\r\n").split("\r\n")
        assertTrue(lines.none { '\n' in it }, "строки только через CRLF")
        assertTrue(lines.all { it.encodeToByteArray().size <= 75 }, "строка длиннее 75 байт")
        val uids = lines.filter { it.startsWith("UID:") }
        assertEquals(ics.split("BEGIN:VEVENT").size - 1, uids.size, "по одному UID на событие")
        assertEquals(uids.size, uids.toSet().size, "UID различаются")
    }

    @Test
    fun foldingKeepsLogicalLineAndLimitsOctets() {
        // Эмодзи (суррогатная пара, 4 байта) и кириллица (2 байта) проходят
        // через каждую позицию возле границы в 75 октетов.
        for (pad in 55..80) {
            val line = "a".repeat(pad) + "😀я😀яz"
            val folded = IcsExporter.fold(line)
            val physical = folded.split("\r\n")
            assertTrue(physical.all { it.encodeToByteArray().size <= 75 }, "pad=$pad")
            assertTrue(physical.drop(1).all { it.startsWith(" ") }, "pad=$pad")
            assertEquals(line, folded.replace("\r\n ", ""), "pad=$pad")
        }
    }

    @Test
    fun longEmojiSubjectSurvivesUnfolding() {
        val subject = "Экзамен 😀 по информатике и вычислительной технике 😀 для групп бакалавриата"
        val one = WeekSchedule(listOf(DaySchedule("Понедельник", listOf(lesson("08:15 - 09:45", subject, Frequency.WEEKLY)))))
        val ics = IcsExporter.export(
            one, "2бИВТ1", today = LocalDate(2026, 10, 7), currentWeekType = WeekType.DENOMINATOR,
            weekCalendar = emptyList(), calendar = calendar, stamp = Instant.parse("2026-10-07T09:00:00Z"),
        )
        assertTrue(ics.removeSuffix("\r\n").split("\r\n").all { it.encodeToByteArray().size <= 75 })
        assertTrue(ics.replace("\r\n ", "").contains("\r\nSUMMARY:$subject\r\n"))
    }

    @Test
    fun textValuesAreEscapedPerRfc5545() {
        // Обратный слэш экранируется первым, иначе слэши, добавленные
        // экранированием запятой и точки с запятой, удвоились бы.
        val subject = "a\\,b;c\nd"
        val one = WeekSchedule(listOf(DaySchedule("Понедельник", listOf(
            Lesson("08:15 - 09:45", subject, LessonType.PRACTICE, Frequency.WEEKLY, "617л, 618л", "Фурсов С.Б."),
        ))))
        val lines = IcsExporter.export(
            one, "2бИВТ1", today = LocalDate(2026, 10, 7), currentWeekType = WeekType.DENOMINATOR,
            weekCalendar = emptyList(), calendar = calendar, stamp = Instant.parse("2026-10-07T09:00:00Z"),
        ).replace("\r\n ", "").split("\r\n")
        assertTrue("SUMMARY:a\\\\\\,b\\;c\\nd" in lines, lines.filter { it.startsWith("SUMMARY") }.toString())
        assertTrue("LOCATION:617л\\, 618л" in lines)
        assertTrue("DESCRIPTION:Преподаватель: Фурсов С.Б.\\nАудитория: 617л\\, 618л" in lines)
    }

    @Test
    fun lessonStartsAndEndsInMoscowTime() {
        val ics = export(calendar)
        assertTrue("DTSTART;TZID=Europe/Moscow:20261012T081500\r\n" in ics)
        assertTrue("DTEND;TZID=Europe/Moscow:20261012T094500\r\n" in ics)
        assertTrue("DTEND;TZID=Europe/Moscow:20261012T112500\r\n" in ics, "вторая пара 09:55 - 11:25")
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
    fun semesterWithoutTheoryEndsBeforeNextSemesterStart() {
        // В осеннем семестре нет интервалов, весенняя теория начинается 1 февраля:
        // выгрузка не должна тянуться до её конца, а январь – сессия.
        val bareAutumn = calendar.copy(semesters = listOf(SemesterSchedule(2, listOf(
            AcademicActivity(LocalDate(2027, 2, 1), null, ActivityType.SEMESTER_START, "Начало 2-го семестра"),
            AcademicActivity(LocalDate(2027, 2, 1), LocalDate(2027, 6, 3), ActivityType.THEORY, "Теория"),
        ))))
        assertEquals(LocalDate(2026, 12, 31), IcsExporter.exportEnd(LocalDate(2026, 10, 7), bareAutumn))
        assertEquals(LocalDate(2027, 1, 31), IcsExporter.exportEnd(LocalDate(2027, 1, 10), bareAutumn))
        // Весной теория своего семестра по-прежнему задаёт конец.
        assertEquals(LocalDate(2027, 6, 3), IcsExporter.exportEnd(LocalDate(2027, 3, 1), bareAutumn))
    }

    @Test
    fun uidOfLaterLessonSurvivesRemovingEarlierOne() {
        fun uids(vararg lessons: Lesson) = IcsExporter.export(
            WeekSchedule(listOf(DaySchedule("Понедельник", lessons.toList()))), "2бИВТ1",
            today = LocalDate(2026, 10, 7), currentWeekType = WeekType.DENOMINATOR,
            weekCalendar = emptyList(), calendar = calendar, stamp = Instant.parse("2026-10-07T09:00:00Z"),
        ).lines().filter { it.startsWith("UID:") }.toSet()
        val early = lesson("08:15 - 09:45", "Ранняя", Frequency.WEEKLY)
        val late = lesson("09:55 - 11:25", "Поздняя", Frequency.WEEKLY)
        assertEquals(uids(late), uids(early, late).filter { "T0955" in it }.toSet())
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
    fun lastTheoryDayIsIncluded() {
        // 30 октября — последний день теории, на него приходится пара.
        val withFriday = WeekSchedule(listOf(
            DaySchedule("Пятница", listOf(lesson("08:15 - 09:45", "Последняя", Frequency.WEEKLY))),
        ))
        val ics = IcsExporter.export(
            withFriday, "2бИВТ1", today = LocalDate(2026, 10, 7), currentWeekType = WeekType.DENOMINATOR,
            weekCalendar = emptyList(), calendar = calendar, stamp = Instant.parse("2026-10-07T09:00:00Z"),
        )
        assertEquals(listOf("20261009", "20261016", "20261023", "20261030"), starts(ics, "Последняя"))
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
