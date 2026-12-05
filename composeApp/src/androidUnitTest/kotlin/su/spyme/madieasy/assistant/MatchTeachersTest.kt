package su.spyme.madieasy.assistant

import su.spyme.madieasy.data.model.ScheduleSubject
import kotlin.test.Test
import kotlin.test.assertEquals

class MatchTeachersTest {

    private val all = listOf("Иванов И.И.", "Иванова А.П.", "Петров С.Б.").map { ScheduleSubject.Teacher(it) }

    @Test
    fun `точное ФИО отсекает однофамильцев, фамилия без инициалов – нет`() {
        assertEquals(listOf("Иванов И.И."), matchTeachers(all, "иванов и.и.").map { it.displayName })
        assertEquals(2, matchTeachers(all, "Иванов").size)
        assertEquals(listOf("Петров С.Б."), matchTeachers(all, "Петров Сергей").map { it.displayName })
    }
}
