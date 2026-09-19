package su.spyme.madieasy.data.parser

import su.spyme.madieasy.data.model.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class TeacherScheduleParserTest {

    @Test
    fun parseTeacherList_extracts_teachers() {
        val html = """
            <select id="prepChoose">
                <option value="0">-- Выберите --</option>
                <option value="100">Иванов Иван Иванович</option>
                <option value="200">Петрова  Мария  Сергеевна</option>
            </select>
        """.trimIndent()

        val teachers = TeacherScheduleParser.parseTeacherList(html)
        assertEquals(2, teachers.size)
        assertEquals(Teacher(100, "Иванов Иван Иванович"), teachers[0])
        assertEquals(Teacher(200, "Петрова Мария Сергеевна"), teachers[1])
    }

    @Test
    fun parseTeacherList_filters_zero_and_empty() {
        val html = """
            <select id="prepChoose">
                <option value="0"></option>
                <option value="-1">Invalid</option>
                <option value="50">Valid Teacher</option>
            </select>
        """.trimIndent()
        val teachers = TeacherScheduleParser.parseTeacherList(html)
        assertEquals(1, teachers.size)
        assertEquals(50, teachers[0].id)
    }

    @Test
    fun parseCurrentTerm_reads_selected_year_and_checked_semester() {
        val html = """
            <table class="selectors"><tr><td>
            <select id="year_sel"><option value="27">2027 - 2028<option value="26" SELECTED>2026 - 2027<option value="25">2025 - 2026</select>
            </td><td>
            <input id="sem_sel_a" name="semno" type="radio" value="1" checked>Осенний
            <input id="sem_sel_s" name="semno" type="radio" value="2">Весенний
            </td></tr></table>
        """.trimIndent()
        assertEquals(AcademicTerm(yearId = 26, semNo = 1), TeacherScheduleParser.parseCurrentTerm(html))
    }

    @Test
    fun parseCurrentTerm_fails_without_selection() {
        assertFailsWith<IllegalStateException> {
            TeacherScheduleParser.parseCurrentTerm("""<select id="year_sel"><option value="26">x</select>""")
        }
    }

    @Test
    fun parseSchedule_parses_days_and_merges_groups() {
        val html = """
            <table>
                <tr><th colspan="6">Понедельник</th></tr>
                <tr>
                    <td>09:00-10:30</td>
                    <td>1бИТСн1</td>
                    <td>Математика</td>
                    <td>Лекция</td>
                    <td>Еженедельно</td>
                    <td>101</td>
                </tr>
                <tr>
                    <td>09:00-10:30</td>
                    <td>1бИТСн2</td>
                    <td>Математика</td>
                    <td>Лекция</td>
                    <td>Еженедельно</td>
                    <td>101</td>
                </tr>
                <tr>
                    <td>10:45-12:15</td>
                    <td>2бАСУ1</td>
                    <td>Физика</td>
                    <td>Практика</td>
                    <td>Числитель</td>
                    <td>202</td>
                </tr>
            </table>
        """.trimIndent()

        val schedule = TeacherScheduleParser.parseSchedule(html)
        assertNotNull(schedule)
        assertEquals(1, schedule.days.size)

        val monday = schedule.days[0]
        assertEquals("Понедельник", monday.dayOfWeek)
        assertEquals(2, monday.lessons.size)

        val math = monday.lessons[0]
        assertEquals("Математика", math.subject)
        assertEquals(listOf("1бИТСн1", "1бИТСн2"), math.groups)
        assertEquals(LessonType.LECTURE, math.type)
        assertEquals(Frequency.WEEKLY, math.frequency)

        val physics = monday.lessons[1]
        assertEquals("Физика", physics.subject)
        assertEquals(listOf("2бАСУ1"), physics.groups)
        assertEquals(Frequency.NUMERATOR, physics.frequency)
    }

    @Test
    fun parseSchedule_returns_null_for_empty() {
        assertNull(TeacherScheduleParser.parseSchedule(""))
    }

    @Test
    fun parseSchedule_returns_null_for_not_found() {
        assertNull(TeacherScheduleParser.parseSchedule("Информация не найдена"))
    }
}
