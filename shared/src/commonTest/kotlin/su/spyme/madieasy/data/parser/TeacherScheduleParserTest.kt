package su.spyme.madieasy.data.parser

import su.spyme.madieasy.data.model.Frequency
import su.spyme.madieasy.data.model.LessonType
import su.spyme.madieasy.data.model.TeacherLesson
import kotlin.test.Test
import kotlin.test.assertEquals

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
}
