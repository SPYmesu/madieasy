package su.spyme.madieasy.data.parser

import su.spyme.madieasy.data.model.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.assertFalse

class CurriculumParserTest {

    @Test
    fun parseSelectors_extracts_all() {
        val html = """
            <select id="year_sel">
                <option value="25">2025-2026</option>
            </select>
            <select id="forma_sel">
                <option value="1">Дневная</option>
            </select>
            <select id="spec_sel">
                <option value="0">--</option>
                <option value="15">Ст. 3++ - бИТСн - ИТС (090302н)</option>
            </select>
            <select id="kurs_sel">
                <option value="1">1 Курс Осенний семестр</option>
                <option value="2">1 Курс Весенний семестр</option>
                <option value="3">2 Курс Осенний семестр</option>
            </select>
        """.trimIndent()

        val sel = CurriculumParser.parseSelectors(html)
        assertEquals(1, sel.years.size)
        assertEquals(1, sel.forms.size)
        assertEquals(1, sel.specialties.size)
        assertEquals(3, sel.courses.size)

        val firstCourse = sel.courses[0]
        assertEquals(1, firstCourse.id)
        assertEquals(1, firstCourse.course)
        assertTrue(firstCourse.isAutumn)

        val secondCourse = sel.courses[1]
        assertEquals(2, secondCourse.id)
        assertEquals(1, secondCourse.course)
        assertFalse(secondCourse.isAutumn)

        val thirdCourse = sel.courses[2]
        assertEquals(3, thirdCourse.id)
        assertEquals(2, thirdCourse.course)
        assertTrue(thirdCourse.isAutumn)
    }

    @Test
    fun parseCurriculum_basic() {
        val html = """
            <table class="selectors">
                <tr><th>Стандарт</th><td>ФГОС 3++</td></tr>
                <tr><th>Уровень</th><td>Бакалавриат</td></tr>
                <tr><th>Учебный год</th><td>2025-2026</td></tr>
                <tr><th>Форма обучения</th><td>Дневная</td></tr>
                <tr><th>Курс/Семестр</th><td>2 Курс Осенний</td></tr>
                <tr><th>Недель в семестре</th><td>17</td></tr>
            </table>
            <table class="timetable">
                <tr>
                    <td><b>Дисциплина</b></td>
                    <td><b>Лекции</b></td>
                    <td><b>Практ.</b></td>
                    <td><b>Лаб.</b></td>
                    <td><b>КР</b></td>
                    <td><b>КП</b></td>
                    <td><b>Зачёт</b></td>
                    <td><b>Экзамен</b></td>
                    <td><b>Практика</b></td>
                    <td><b>РГР</b></td>
                    <td><b>Реферат</b></td>
                </tr>
                <tr>
                    <td>Математика</td>
                    <td>34</td>
                    <td>17</td>
                    <td>0</td>
                    <td>—</td>
                    <td>—</td>
                    <td>—</td>
                    <td>+</td>
                    <td>0</td>
                    <td>1</td>
                    <td>—</td>
                </tr>
                <tr>
                    <td>Физика</td>
                    <td>17</td>
                    <td>0</td>
                    <td>34</td>
                    <td>+</td>
                    <td>—</td>
                    <td>+</td>
                    <td>—</td>
                    <td>0</td>
                    <td>0</td>
                    <td>0</td>
                </tr>
            </table>
        """.trimIndent()

        val curriculum = CurriculumParser.parseCurriculum(html)
        assertNotNull(curriculum)
        assertEquals("ФГОС 3++", curriculum.meta.standard)
        assertEquals(17, curriculum.meta.weeksInSemester)
        assertEquals(2, curriculum.disciplines.size)

        val math = curriculum.disciplines[0]
        assertEquals("Математика", math.name)
        assertEquals(34, math.lectureHours)
        assertEquals(17, math.practiceHours)
        assertEquals(0, math.labHours)
        assertFalse(math.hasCourseWork)
        assertFalse(math.hasCourseProject)
        assertFalse(math.hasZachet)
        assertTrue(math.hasExam)
        assertEquals(1, math.rgrCount)

        val physics = curriculum.disciplines[1]
        assertEquals("Физика", physics.name)
        assertEquals(34, physics.labHours)
        assertTrue(physics.hasCourseWork)
        assertTrue(physics.hasZachet)
        assertFalse(physics.hasExam)
    }

    @Test
    fun parseCurriculum_returns_null_for_not_found() {
        assertNull(CurriculumParser.parseCurriculum("Информация не найдена"))
    }
}
