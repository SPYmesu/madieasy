package su.spyme.madieasy.server.bot

import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import su.spyme.madieasy.data.model.DayStatus
import su.spyme.madieasy.data.model.Exam
import su.spyme.madieasy.data.model.ExamScheduleState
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
import su.spyme.madieasy.data.model.ZaochLesson
import su.spyme.madieasy.server.webapp.zaochStartParam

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
    fun `в строке пары есть время, тип, преподаватель и аудитория`() {
        val html = formatScheduleMessage(group, LocalDate(2026, 9, 7), WeekType.NUMERATOR, schedule)
        val rows = Regex("<tr>.*?</tr>").findAll(html).map { it.value }.toList()

        // rows[0] — шапка таблицы.
        assertEquals(
            """<tr><td valign="top"><b>09:00-10:30</b></td><td><b>Матанализ &amp; &lt;алгебра&gt;</b><br>лек. · Иванов И.И.</td>""" +
                """<td align="center" valign="top">402</td></tr>""",
            rows[1],
        )
        // Без преподавателя и аудитории — ни пустого « · », ни лишнего текста.
        assertEquals(
            """<tr><td valign="top"><b>10:40-12:10</b></td><td><b>Физика</b> <i>(числитель)</i><br>лаб.</td>""" +
                """<td align="center" valign="top"></td></tr>""",
            rows[2],
        )
    }

    @Test
    fun `HTML в названии группы, аудитории и преподавателе экранируется`() {
        val hostile = WeekSchedule(
            days = listOf(DaySchedule("Понедельник", listOf(
                Lesson("09:00-10:30", "Физика", LessonType.PRACTICE, Frequency.WEEKLY, "<b>402</b>", "Петров <i>П.П.</i> & Ко"),
            )))
        )
        val html = formatScheduleMessage(Group(1, "<u>1бИТСн3</u>"), LocalDate(2026, 9, 7), WeekType.NUMERATOR, hostile)

        assertTrue("<h3>📚 &lt;u&gt;1бИТСн3&lt;/u&gt;</h3>" in html, html)
        assertTrue("практ. · Петров &lt;i&gt;П.П.&lt;/i&gt; &amp; Ко" in html, html)
        assertTrue(">&lt;b&gt;402&lt;/b&gt;</td>" in html, html)
        assertTrue("<u>" !in html && "<i>П.П." !in html && "<b>402" !in html, html)
    }

    @Test
    fun `не загрузившееся расписание не выдаётся за «Нет занятий»`() {
        val html = formatScheduleMessage(group, LocalDate(2026, 9, 7), WeekType.NUMERATOR, null)

        assertTrue("не загрузилось" in html, html)
        assertTrue("Нет занятий" !in html, html)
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

    @Test
    fun `в каникулы, праздник и вне семестра вместо пар — тип дня`() {
        val monday = LocalDate(2026, 9, 7)
        fun msg(status: DayStatus) = formatScheduleMessage(group, monday, WeekType.NUMERATOR, schedule, status)

        val vacation = msg(DayStatus.Vacation("Каникулы зимние"))
        assertTrue("<b>Каникулы</b><br>Каникулы зимние" in vacation, vacation)
        assertTrue("<table" !in vacation && "числитель" !in vacation, vacation)
        assertTrue("<p><b>Каникулы</b></p>" in msg(DayStatus.Vacation("каникулы")))
        assertTrue("Праздничный день" in msg(DayStatus.Holiday("2026-09-07")))
        assertTrue("Семестр ещё не начался" in msg(DayStatus.NotInSemester))
    }

    @Test
    fun `день сессии — экзамены этого дня или ближайший`() {
        val exams = ExamScheduleState.Ready(listOf(
            Exam("Физика", LocalDateTime(2026, 1, 14, 9, 0), "402", "Петров П.П."),
            Exam("Матанализ", LocalDateTime(2026, 1, 12, 10, 0), "1008л", ""),
        ))
        fun msg(day: LocalDate, state: ExamScheduleState?) =
            formatScheduleMessage(group, day, WeekType.NUMERATOR, schedule, DayStatus.ExamSession, state)

        val examDay = msg(LocalDate(2026, 1, 12), exams)
        assertTrue("Экзаменационная сессия" in examDay, examDay)
        assertTrue("<b>10:00</b></td><td><b>Матанализ</b></td>" in examDay, examDay)
        assertTrue("Физика" !in examDay && "Иванов" !in examDay, examDay)

        val gap = msg(LocalDate(2026, 1, 13), exams)
        assertTrue("В этот день экзаменов нет. Ближайший — 14 января: <b>Физика</b>." in gap, gap)
        assertTrue("откроет расписание экзаменов 20 декабря" in msg(LocalDate(2026, 1, 13), ExamScheduleState.NotYet(LocalDate(2025, 12, 20))))
        assertTrue("не загрузилось" in msg(LocalDate(2026, 1, 13), null))
    }

    private val zaoch = listOf(
        ZaochLesson(LocalDate(2026, 10, 24), "16:00", "Философия (зач)", "Дремлюгин Д.М.", "808н", isExam = true),
        ZaochLesson(LocalDate(2026, 10, 24), "10:00", "Матанализ", "", "1008л"),
        ZaochLesson(LocalDate(2026, 10, 26), "10:00", "Физика", "", ""),
    )

    @Test
    fun `заочная карточка — пары только своего дня, по времени, сессия помечена`() {
        val html = formatZaochMessage("1ЗА1", LocalDate(2026, 10, 24), zaoch)
        val rows = Regex("<tr>.*?</tr>").findAll(html).map { it.value }.toList()

        assertTrue(html.startsWith("<h3>📚 1ЗА1</h3><p>Суббота, 24 октября · <i>заочное</i></p>"), html)
        assertEquals(3, rows.size, html)
        assertTrue("Матанализ</b></td>" in rows[1], rows[1])
        assertTrue("<b>Философия (зач)</b><br>сессия · Дремлюгин Д.М.</td>" in rows[2], rows[2])
        assertTrue("Физика" !in html, html)
    }

    @Test
    fun `заочная карточка без пар впереди`() {
        assertTrue("Нет занятий." in formatZaochMessage("1ЗА1", LocalDate(2026, 10, 25), zaoch))
        assertTrue("занятий больше нет" in formatZaochMessage("1ЗА1", null, zaoch))
    }

    @Test
    fun `кнопка несёт дату карточки спереди и влезает в лимит Telegram`() {
        assertEquals("d20261024-group-1234", datedStartParam(LocalDate(2026, 10, 24), "group-1234"))
        assertEquals("group-1234", datedStartParam(null, "group-1234"))
        val zaoch = datedStartParam(LocalDate(2026, 1, 5), zaochStartParam("3ЗбМСДс1"))
        assertTrue(zaoch.startsWith("d20260105-zgroup-") && zaoch.length <= 64, zaoch)
    }

    @Test
    fun `имя заочной группы восстанавливается из id карточки`() {
        assertEquals("1ЗбУТПс1", zaochNameFromResultId("${zaochStartParam("1ЗбУТПс1")}:next"))
        assertEquals(null, zaochNameFromResultId("1234-today"))
    }
}
