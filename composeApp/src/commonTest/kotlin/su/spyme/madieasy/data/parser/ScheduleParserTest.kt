package su.spyme.madieasy.data.parser

import su.spyme.madieasy.data.model.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ScheduleParserTest {

    @Test
    fun parseWeekType_numerator() {
        val json = """{"aaData":["ч"]}"""
        assertEquals(WeekType.NUMERATOR, ScheduleParser.parseWeekType(json))
    }

    @Test
    fun parseWeekType_denominator() {
        val json = """{"aaData":["з"]}"""
        assertEquals(WeekType.DENOMINATOR, ScheduleParser.parseWeekType(json))
    }

    @Test
    fun parseWeekType_unknown_on_bad_input() {
        assertEquals(WeekType.UNKNOWN, ScheduleParser.parseWeekType("invalid"))
        assertEquals(WeekType.UNKNOWN, ScheduleParser.parseWeekType(""))
        assertEquals(WeekType.UNKNOWN, ScheduleParser.parseWeekType("""{"aaData":["x"]}"""))
    }

    @Test
    fun parseGroups_extracts_id_and_name() {
        val html = """
            <ul>
                <li value="0">-- Выберите группу --</li>
                <li value="123">1бИТСн1</li>
                <li value="456">2бАСУ2</li>
            </ul>
        """.trimIndent()
        val groups = ScheduleParser.parseGroups(html)
        assertEquals(2, groups.size)
        assertEquals(Group(123, "1бИТСн1"), groups[0])
        assertEquals(Group(456, "2бАСУ2"), groups[1])
    }

    @Test
    fun parseSchedule_parses_days_and_lessons() {
        val html = """
            <table>
                <tr><th colspan="6">Понедельник</th></tr>
                <tr>
                    <td><b>Время занятий</b></td>
                    <td><b>Дисциплина</b></td>
                    <td><b>Вид занятий</b></td>
                    <td><b>Периодичность</b></td>
                    <td><b>Аудитория</b></td>
                    <td><b>Преподаватель</b></td>
                </tr>
                <tr>
                    <td>09:00-10:30</td>
                    <td>Математика</td>
                    <td>Лекция</td>
                    <td>Еженедельно</td>
                    <td>101</td>
                    <td>Иванов И.И.</td>
                </tr>
                <tr>
                    <td>10:45-12:15</td>
                    <td>Физика</td>
                    <td>Практика</td>
                    <td>Числитель</td>
                    <td>202</td>
                    <td>Петров П.П.</td>
                </tr>
                <tr><th colspan="6">Вторник</th></tr>
                <tr>
                    <td>09:00-10:30</td>
                    <td>Информатика</td>
                    <td>Лабораторная</td>
                    <td>Знаменатель</td>
                    <td>303</td>
                    <td>Сидоров С.С.</td>
                </tr>
            </table>
        """.trimIndent()

        val schedule = ScheduleParser.parseSchedule(html)
        assertEquals(2, schedule.days.size)

        val monday = schedule.days[0]
        assertEquals("Понедельник", monday.dayOfWeek)
        assertEquals(2, monday.lessons.size)

        val math = monday.lessons[0]
        assertEquals("09:00-10:30", math.time)
        assertEquals("Математика", math.subject)
        assertEquals(LessonType.LECTURE, math.type)
        assertEquals(Frequency.WEEKLY, math.frequency)
        assertEquals("101", math.room)
        assertEquals("Иванов И.И.", math.teacher)

        val physics = monday.lessons[1]
        assertEquals(LessonType.PRACTICE, physics.type)
        assertEquals(Frequency.NUMERATOR, physics.frequency)

        val tuesday = schedule.days[1]
        assertEquals("Вторник", tuesday.dayOfWeek)
        assertEquals(1, tuesday.lessons.size)
        assertEquals(LessonType.LAB, tuesday.lessons[0].type)
        assertEquals(Frequency.DENOMINATOR, tuesday.lessons[0].frequency)
    }

    @Test
    fun parseSchedule_skips_empty_subjects() {
        val html = """
            <table>
                <tr><th colspan="6">Среда</th></tr>
                <tr>
                    <td>09:00-10:30</td>
                    <td></td>
                    <td>Лекция</td>
                    <td>Еженедельно</td>
                    <td>101</td>
                    <td>Иванов</td>
                </tr>
            </table>
        """.trimIndent()
        val schedule = ScheduleParser.parseSchedule(html)
        assertTrue(schedule.days.isEmpty())
    }

    @Test
    fun parseSchedule_monthly_frequency() {
        val html = """
            <table>
                <tr><th colspan="6">Четверг</th></tr>
                <tr>
                    <td>09:00-10:30</td>
                    <td>Химия</td>
                    <td>Лекция</td>
                    <td>Числитель 1 раз в месяц</td>
                    <td>101</td>
                    <td>Иванов</td>
                </tr>
                <tr>
                    <td>10:45-12:15</td>
                    <td>Биология</td>
                    <td>Семинар</td>
                    <td>Знаменатель 1 раз в месяц</td>
                    <td>102</td>
                    <td>Петров</td>
                </tr>
            </table>
        """.trimIndent()
        val schedule = ScheduleParser.parseSchedule(html)
        assertEquals(Frequency.NUMERATOR_MONTHLY, schedule.days[0].lessons[0].frequency)
        assertEquals(Frequency.DENOMINATOR_MONTHLY, schedule.days[0].lessons[1].frequency)
        assertEquals(LessonType.PRACTICE, schedule.days[0].lessons[1].type)
    }

    // Хвост расписания 3А1 у МАДИ: блок «Полнодневные занятия» после субботы.
    @Test
    fun parseSchedule_all_day_activities() {
        val html = """
            <table>
            <tr><th colspan=6>Суббота</th></tr>
            <tr>
                <td>12:20 - 13:50</td>
                <td style="white-space:pre-wrap">История транспортной инфраструктуры</td>
                <td>Практические занятия /семинар/</td>
                <td>Знаменатель</td>
                <td>470, 473</td>
                <td>Егорова Т.Н.</td>
            </tr><tr>
                <th colspan="6"><b>Полнодневные занятия</b></td>
            </tr>
            <tr>
                <td colspan="2" rowspan="1">Среда</td>
                <td colspan="2" rowspan="1">День самостоятельной работы</td>
                <td colspan="2" rowspan="1">Еженедельно</td>
            </tr><tr>
                <td colspan="2" rowspan="1">Суббота</td>
                <td colspan="2" rowspan="1">День курсового проектирования и занятий под руков. препод.</td>
                <td colspan="2" rowspan="1">Числитель</td>
            </tr></table>
        """.trimIndent()
        val schedule = ScheduleParser.parseSchedule(html)
        assertEquals(listOf("Среда", "Суббота"), schedule.days.map { it.dayOfWeek })

        val wednesday = schedule.days[0]
        assertTrue(wednesday.lessons.isEmpty())
        assertEquals(listOf(AllDayActivity("День самостоятельной работы", Frequency.WEEKLY)), wednesday.allDay)

        val saturday = schedule.days[1]
        assertEquals(1, saturday.lessons.size)
        assertEquals(Frequency.NUMERATOR, saturday.allDay.single().frequency)
    }

    private fun lessonRow(type: String, frequency: String, room: String = "101", teacher: String = "Иванов И.И.") =
        "<tr><td>09:00-10:30</td><td>Дисциплина</td><td>$type</td><td>$frequency</td><td>$room</td><td>$teacher</td></tr>"

    private fun parseOneLesson(type: String, frequency: String): Lesson {
        val html = "<table><tr><th colspan=\"6\">Понедельник</th></tr>${lessonRow(type, frequency)}</table>"
        return ScheduleParser.parseSchedule(html).days.single().lessons.single()
    }

    // Подгруппы: одно время, разные аудитории и преподаватели — пары не сливаются.
    @Test
    fun parseSchedule_keeps_simultaneous_lessons_of_subgroups() {
        val html = "<table><tr><th colspan=\"6\">Пятница</th></tr>" +
            lessonRow("Лабораторные занятия", "Еженедельно", room = "418л", teacher = "Лебедев П.И.") +
            lessonRow("Лабораторные занятия", "Еженедельно", room = "420л", teacher = "Фёдоров К.О.") +
            "</table>"

        val lessons = ScheduleParser.parseSchedule(html).days.single().lessons

        assertEquals(listOf("418л", "420л"), lessons.map { it.room })
        assertEquals(listOf("Лебедев П.И.", "Фёдоров К.О."), lessons.map { it.teacher })
    }

    @Test
    fun lessonType_by_madi_labels() {
        val expected = mapOf(
            "Лекция" to LessonType.LECTURE,
            "Лекции" to LessonType.LECTURE,
            "Практические занятия /семинар/" to LessonType.PRACTICE,
            "Семинар" to LessonType.PRACTICE,
            "Лабораторные занятия" to LessonType.LAB,
            "" to LessonType.OTHER,
        )
        for ((label, type) in expected) {
            assertEquals(type, parseOneLesson(label, "Еженедельно").type, "вид занятия «$label»")
        }
    }

    @Test
    fun frequency_by_madi_labels() {
        val expected = mapOf(
            "Еженедельно" to Frequency.WEEKLY,
            "Числитель" to Frequency.NUMERATOR,
            "Знаменатель" to Frequency.DENOMINATOR,
            "Числитель 1 раз в месяц" to Frequency.NUMERATOR_MONTHLY,
            "Знаменатель 1 раз в месяц" to Frequency.DENOMINATOR_MONTHLY,
            "" to Frequency.OTHER,
        )
        for ((label, frequency) in expected) {
            assertEquals(frequency, parseOneLesson("Лекция", label).frequency, "периодичность «$label»")
        }
    }
}
