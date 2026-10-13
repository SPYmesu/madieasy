package su.spyme.madieasy.data.parser

import kotlinx.datetime.LocalDate
import su.spyme.madieasy.data.model.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class CalendarParserTest {

    @Test
    fun parseEducationLevels_extracts_levels() {
        val html = """
            <select id="kvl_id">
                <option value="0">-- Выберите --</option>
                <option value="2">Бакалавриат</option>
                <option value="8">Магистратура</option>
            </select>
        """.trimIndent()

        val levels = CalendarParser.parseEducationLevels(html)
        assertEquals(2, levels.size)
        assertEquals(EducationLevel.BACHELOR, levels[0])
        assertEquals(EducationLevel.MASTER, levels[1])
    }

    @Test
    fun parseSelectors_extracts_all_selects() {
        val html = """
            <select id="year_sel">
                <option value="25">2025-2026</option>
                <option value="24">2024-2025</option>
            </select>
            <select id="forma_sel">
                <option value="1">Дневная</option>
                <option value="2">Вечерняя</option>
            </select>
            <select id="spec_sel">
                <option value="0">--</option>
                <option value="10">ИТС</option>
            </select>
            <select id="kurs_sel">
                <option value="1">1</option>
                <option value="2">2</option>
            </select>
        """.trimIndent()

        val sel = CalendarParser.parseSelectors(html)
        assertEquals(2, sel.years.size)
        assertEquals(AcademicYearOption(25, "2025-2026"), sel.years[0])
        assertEquals(2, sel.forms.size)
        assertEquals(StudyForm.DAY, sel.forms[0])
        assertEquals(1, sel.specialties.size)
        assertEquals(10, sel.specialties[0].id)
        assertEquals(listOf(1, 2), sel.courses)
    }

    @Test
    fun parseCalendar_full() {
        val html = """
            <table id="uch_info">
                <tr><th>Стандарт</th><td>ФГОС 3++</td></tr>
                <tr><th>Уровень</th><td>Бакалавриат</td></tr>
                <tr><th>Учебный год</th><td>2025-2026</td></tr>
                <tr><th>Форма обучения</th><td>Дневная</td></tr>
                <tr><th>Курс</th><td>2</td></tr>
                <tr><th>Начало 1 семестра</th><td>01-09-2025</td></tr>
                <tr><th>Начало 2 семестра</th><td>09-02-2026</td></tr>
            </table>
            <table id="holidays">
                <tr><td>04-11-2025</td></tr>
                <tr><td>01-01-2026 - 08-01-2026</td></tr>
            </table>
            <table class="timetable">
                <tr><th colspan="3">1 Семестр</th></tr>
                <tr><td><b>Начало</b></td><td><b>Конец</b></td><td><b>Вид</b></td></tr>
                <tr><td>01-09-2025</td><td>--</td><td>Начало семестра</td></tr>
                <tr><td>01-09-2025</td><td>20-12-2025</td><td>Теоретическое обучение</td></tr>
                <tr><td>22-12-2025</td><td>18-01-2026</td><td>Экзаменационная сессия</td></tr>
                <tr><td>19-01-2026</td><td>08-02-2026</td><td>Каникулы</td></tr>
                <tr><th colspan="3">2 Семестр</th></tr>
                <tr><td>09-02-2026</td><td>30-05-2026</td><td>Теоретическое обучение</td></tr>
                <tr><td>01-06-2026</td><td>28-06-2026</td><td>Производственная практика</td></tr>
            </table>
        """.trimIndent()

        val cal = CalendarParser.parseCalendar(html)
        assertNotNull(cal)

        assertEquals("ФГОС 3++", cal.meta.standard)
        assertEquals("Бакалавриат", cal.meta.level)
        assertEquals("2025-2026", cal.meta.year)
        assertEquals("Дневная", cal.meta.form)
        assertEquals(2, cal.meta.course)
        assertEquals(LocalDate(2025, 9, 1), cal.meta.semester1Start)
        assertEquals(LocalDate(2026, 2, 9), cal.meta.semester2Start)

        assertEquals(2, cal.holidays.size)
        assertEquals(LocalDate(2025, 11, 4), cal.holidays[0].start)
        assertEquals(LocalDate(2025, 11, 4), cal.holidays[0].end)
        assertEquals(LocalDate(2026, 1, 1), cal.holidays[1].start)
        assertEquals(LocalDate(2026, 1, 8), cal.holidays[1].end)

        assertEquals(2, cal.semesters.size)
        assertEquals(1, cal.semesters[0].number)
        assertEquals(4, cal.semesters[0].activities.size)
        assertEquals(ActivityType.SEMESTER_START, cal.semesters[0].activities[0].type)
        assertEquals(ActivityType.THEORY, cal.semesters[0].activities[1].type)
        assertEquals(ActivityType.EXAM_SESSION, cal.semesters[0].activities[2].type)
        assertEquals(ActivityType.VACATION, cal.semesters[0].activities[3].type)

        val start = cal.semesters[0].activities[0]
        assertEquals(LocalDate(2025, 9, 1), start.start)
        assertNull(start.end)
        assertEquals("Начало семестра", start.rawTitle)

        val exams = cal.semesters[0].activities[2]
        assertEquals(LocalDate(2025, 12, 22), exams.start)
        assertEquals(LocalDate(2026, 1, 18), exams.end)
        assertEquals("Экзаменационная сессия", exams.rawTitle)

        assertEquals(2, cal.semesters[1].number)
        assertEquals(2, cal.semesters[1].activities.size)
        val internship = cal.semesters[1].activities[1]
        assertEquals(ActivityType.INTERNSHIP_PRODUCTION, internship.type)
        assertEquals(LocalDate(2026, 6, 1), internship.start)
        assertEquals(LocalDate(2026, 6, 28), internship.end)
        assertEquals("Производственная практика", internship.rawTitle)
    }

    // Виды деятельности из справочника МАДИ (docs/MADI_API.md, calendar).
    @Test
    fun parseCalendar_classifies_madi_activities() {
        val titles = listOf(
            "Начало 1-го семестра" to ActivityType.SEMESTER_START,
            "Теоретические занятия" to ActivityType.THEORY,
            "Экзаменационная сессия" to ActivityType.EXAM_SESSION,
            "Производственная практика" to ActivityType.INTERNSHIP_PRODUCTION,
            "Учебная практика" to ActivityType.INTERNSHIP_ACADEMIC,
            "Каникулы" to ActivityType.VACATION,
        )
        val rows = titles.joinToString("") { (title, _) -> "<tr><td>01-09-2025</td><td>20-12-2025</td><td>$title</td></tr>" }
        val html = """
            <table id="uch_info"><tr><th>Курс</th><td>1</td></tr></table>
            <table class="timetable"><tr><th colspan="3">1 Семестр</th></tr>$rows</table>
        """.trimIndent()

        val activities = CalendarParser.parseCalendar(html)!!.semesters.single().activities

        assertEquals(titles.map { it.second }, activities.map { it.type })
    }

    @Test
    fun parseCalendar_returns_null_for_not_found() {
        assertNull(CalendarParser.parseCalendar("Информация не найдена"))
    }

    @Test
    fun parseCalendar_returns_null_without_meta_table() {
        assertNull(CalendarParser.parseCalendar("<div>some content</div>"))
    }
}
