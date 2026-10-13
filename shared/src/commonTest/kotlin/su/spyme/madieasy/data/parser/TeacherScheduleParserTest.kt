package su.spyme.madieasy.data.parser

import su.spyme.madieasy.data.model.AcademicTerm
import su.spyme.madieasy.data.model.Frequency
import su.spyme.madieasy.data.model.LessonType
import su.spyme.madieasy.data.model.Teacher
import su.spyme.madieasy.data.model.TeacherLesson
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class TeacherScheduleParserTest {

    private fun row(vararg cells: String) = cells.joinToString("", "<tr>", "</tr>") { "<td>$it</td>" }

    @Test
    fun sameLessonOfSeveralGroupsMergesInOrder() {
        val html = "<table>" +
            "<tr><th colspan=6>Понедельник</th></tr>" +
            row("09:00-10:30", "1БАК1", "Физика", "Лекция", "Еженедельно", "101") +
            row("10:40-12:10", "", "Химия", "Лабораторные", "Числитель", "202") +
            row("09:00-10:30", "1БАК2", "Физика", "Лекция", "Еженедельно", "101") +
            row("09:00-10:30", "1БАК1", "Физика", "Лекция", "Еженедельно", "101") +
            "</table>"

        val lessons = TeacherScheduleParser.parseSchedule(html)!!.days.single().lessons

        assertEquals(
            listOf(
                TeacherLesson("09:00-10:30", listOf("1БАК1", "1БАК2"), "Физика", LessonType.LECTURE, Frequency.WEEKLY, "101"),
                TeacherLesson("10:40-12:10", emptyList(), "Химия", LessonType.LAB, Frequency.NUMERATOR, "202"),
            ),
            lessons,
        )
    }

    @Test
    fun parseSchedule_maps_columns_and_splits_days() {
        val html = "<table>" +
            "<tr><th colspan=6>Понедельник</th></tr>" +
            "<tr><td><b>Время занятий</b></td><td><b>Группа</b></td><td><b>Дисциплина</b></td>" +
            "<td><b>Вид занятий</b></td><td><b>Периодичность</b></td><td><b>Аудитория</b></td></tr>" +
            row("10:45-12:15", "2бАСУ1", "Физика", "Практика", "Числитель", "202") +
            "<tr><th colspan=6>Вторник</th></tr>" +
            row("09:00-10:30", "1бИТСн1", "Математика", "Лекция", "Знаменатель", "101") +
            "</table>"

        val days = TeacherScheduleParser.parseSchedule(html)!!.days

        assertEquals(listOf("Понедельник", "Вторник"), days.map { it.dayOfWeek })
        assertEquals(
            listOf(TeacherLesson("10:45-12:15", listOf("2бАСУ1"), "Физика", LessonType.PRACTICE, Frequency.NUMERATOR, "202")),
            days[0].lessons,
        )
        assertEquals(
            listOf(TeacherLesson("09:00-10:30", listOf("1бИТСн1"), "Математика", LessonType.LECTURE, Frequency.DENOMINATOR, "101")),
            days[1].lessons,
        )
    }

    @Test
    fun parseSchedule_returns_null_for_empty() {
        assertNull(TeacherScheduleParser.parseSchedule(""))
    }

    @Test
    fun parseSchedule_returns_null_for_not_found() {
        assertNull(TeacherScheduleParser.parseSchedule("Информация не найдена"))
    }

    @Test
    fun parseTeacherList_extracts_teachers() {
        val html = """
            <select id="prepChoose">
                <option value="0">-- Выберите --</option>
                <option value="100">Иванов Иван Иванович</option>
                <option value="200">Петрова  Мария  Сергеевна</option>
            </select>
        """.trimIndent()

        assertEquals(
            listOf(Teacher(100, "Иванов Иван Иванович"), Teacher(200, "Петрова Мария Сергеевна")),
            TeacherScheduleParser.parseTeacherList(html),
        )
    }

    @Test
    fun parseTeacherList_filters_zero_negative_and_empty_name() {
        val html = """
            <select id="prepChoose">
                <option value="0"></option>
                <option value="-1">Invalid</option>
                <option value="5"></option>
                <option value="50">Valid Teacher</option>
            </select>
        """.trimIndent()

        assertEquals(listOf(Teacher(50, "Valid Teacher")), TeacherScheduleParser.parseTeacherList(html))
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
}
