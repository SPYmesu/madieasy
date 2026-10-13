package su.spyme.madieasy.data.parser

import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import su.spyme.madieasy.data.model.ExamScheduleState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class ExamScheduleParserTest {

    @Test
    fun parse_ready_with_exams() {
        val html = """
            <table class="timetable">
                <tr><th>Предмет</th><th>Дата</th><th>Аудитория</th><th>Преподаватель</th></tr>
                <tr>
                    <td>Математика</td>
                    <td>06-06-2026 10:00</td>
                    <td>101</td>
                    <td>Иванов И.И.</td>
                </tr>
                <tr>
                    <td>Физика</td>
                    <td>10-06-2026 14:00</td>
                    <td>202</td>
                    <td>Петров  П.П.</td>
                </tr>
            </table>
        """.trimIndent()

        val state = ExamScheduleParser.parse(html)
        assertIs<ExamScheduleState.Ready>(state)
        assertEquals(2, state.exams.size)

        val math = state.exams[0]
        assertEquals("Математика", math.subject)
        assertEquals(LocalDateTime(2026, 6, 6, 10, 0), math.dateTime)
        assertEquals("101", math.room)
        assertEquals("Иванов И.И.", math.teacher)

        val physics = state.exams[1]
        assertEquals("Физика", physics.subject)
        assertEquals(LocalDateTime(2026, 6, 10, 14, 0), physics.dateTime)
        assertEquals("Петров П.П.", physics.teacher)
    }

    // Экзамены преподавателя (tab=4): [группа, дата, аудитория, дисциплина].
    @Test
    fun parse_teacher_layout() {
        val html = """
            <table class="timetable">
                <tr><th>Группа</th><th>Дата</th><th>Аудитория</th><th>Дисциплина</th></tr>
                <tr>
                    <td>1бИТСн1</td>
                    <td>06-06-2026 10:00</td>
                    <td>101</td>
                    <td>Математика</td>
                </tr>
            </table>
        """.trimIndent()

        val state = ExamScheduleParser.parse(html, teacherLayout = true)
        assertIs<ExamScheduleState.Ready>(state)
        val exam = state.exams.single()
        assertEquals("Математика", exam.subject)
        assertEquals("1бИТСн1", exam.teacher)
        assertEquals("101", exam.room)
        assertEquals(LocalDateTime(2026, 6, 6, 10, 0), exam.dateTime)
    }

    @Test
    fun parse_skips_unparseable_row_and_keeps_the_rest() {
        val html = """
            <table class="timetable">
                <tr><td>Математика</td><td>06-06-2026 10:00</td><td>101</td><td>Иванов И.И.</td></tr>
                <tr><td>Физика</td><td>по договорённости</td><td>202</td><td>Петров П.П.</td></tr>
            </table>
        """.trimIndent()

        val state = ExamScheduleParser.parse(html)
        assertIs<ExamScheduleState.Ready>(state)
        assertEquals(listOf("Математика"), state.exams.map { it.subject })
    }

    @Test
    fun parse_sorted_by_datetime() {
        val html = """
            <table class="timetable">
                <tr>
                    <td>Физика</td>
                    <td>20-06-2026 10:00</td>
                    <td>101</td>
                    <td>Б</td>
                </tr>
                <tr>
                    <td>Математика</td>
                    <td>05-06-2026 10:00</td>
                    <td>101</td>
                    <td>А</td>
                </tr>
            </table>
        """.trimIndent()

        val state = ExamScheduleParser.parse(html) as ExamScheduleState.Ready
        assertEquals("Математика", state.exams[0].subject)
        assertEquals("Физика", state.exams[1].subject)
    }

    @Test
    fun parse_not_yet() {
        val html = "Расписание экзаменов: информация будет доступна после 01-12-2025"
        val state = ExamScheduleParser.parse(html)
        assertIs<ExamScheduleState.NotYet>(state)
        assertEquals(LocalDate(2025, 12, 1), state.availableFrom)
    }

    @Test
    fun parse_no_data_on_empty() {
        assertIs<ExamScheduleState.NoData>(ExamScheduleParser.parse(""))
    }

    @Test
    fun parse_no_data_on_not_found() {
        val html = "Информация не найдена"
        assertIs<ExamScheduleState.NoData>(ExamScheduleParser.parse(html))
    }

    @Test
    fun parse_no_data_when_no_timetable() {
        val html = "<div>Some random content</div>"
        assertIs<ExamScheduleState.NoData>(ExamScheduleParser.parse(html))
    }
}
