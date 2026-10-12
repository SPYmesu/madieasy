package su.spyme.madieasy.server.bot

import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import su.spyme.madieasy.data.model.AllDayActivity
import su.spyme.madieasy.data.model.DaySchedule
import su.spyme.madieasy.data.model.Frequency
import su.spyme.madieasy.data.model.Group
import su.spyme.madieasy.data.model.Lesson
import su.spyme.madieasy.data.model.LessonType
import su.spyme.madieasy.data.model.WeekSchedule
import su.spyme.madieasy.data.model.WeekType

class ScheduleMessageTest {

    private val group = Group(1234, "1бИТСн3")

    private val schedule = WeekSchedule(
        days = listOf(
            DaySchedule(
                dayOfWeek = "Понедельник",
                lessons = listOf(
                    Lesson("09:00-10:30", "Матанализ & <алгебра>", LessonType.LECTURE, Frequency.WEEKLY, "402", "Иванов И.И."),
                    Lesson("10:40-12:10", "Физика", LessonType.LAB, Frequency.NUMERATOR, "", ""),
                )
            )
        )
    )

    @Test
    fun `карточка собирается таблицей, по строке на пару`() {
        val html = formatScheduleMessage(group, LocalDate(2026, 9, 7), WeekType.NUMERATOR, schedule)

        assertTrue(html.startsWith("<h3>📚 1бИТСн3</h3><p>Понедельник, 7 сентября · <i>числитель</i></p>"), html)
        assertTrue("<table bordered striped compact>" in html, html)
        // Шапка таблицы плюс строка на каждую пару.
        assertEquals(3, Regex("<tr>").findAll(html).count(), html)
        assertTrue("<i>(числитель)</i>" in html, html)
        // Спецсимволы из МАДИ не должны ломать разметку.
        assertTrue("Матанализ &amp; &lt;алгебра&gt;" in html, html)
    }

    @Test
    fun `в воскресенье пар нет`() {
        val html = formatScheduleMessage(group, LocalDate(2026, 9, 6), WeekType.NUMERATOR, schedule)

        assertTrue("Выходной день." in html, html)
        assertTrue("<table" !in html, html)
    }

    @Test
    fun `пары знаменателя в числителе не показываются`() {
        val denominator = WeekSchedule(
            days = listOf(DaySchedule("Понедельник", listOf(
                Lesson("09:00-10:30", "Химия", LessonType.PRACTICE, Frequency.DENOMINATOR, "101", "")
            )))
        )
        val html = formatScheduleMessage(group, LocalDate(2026, 9, 7), WeekType.NUMERATOR, denominator)

        assertTrue("Нет занятий." in html, html)
    }

    @Test
    fun `полнодневное занятие показывается вместо «Нет занятий» и только в свою неделю`() {
        val selfStudy = WeekSchedule(
            days = listOf(DaySchedule("Понедельник", emptyList(), listOf(
                AllDayActivity("День самостоятельной работы", Frequency.NUMERATOR)
            )))
        )
        val numerator = formatScheduleMessage(group, LocalDate(2026, 9, 7), WeekType.NUMERATOR, selfStudy)
        assertTrue("Весь день: <b>День самостоятельной работы</b>" in numerator, numerator)
        assertTrue("Нет занятий." !in numerator, numerator)

        val denominator = formatScheduleMessage(group, LocalDate(2026, 9, 7), WeekType.DENOMINATOR, selfStudy)
        assertTrue("Нет занятий." in denominator, denominator)
    }
}
