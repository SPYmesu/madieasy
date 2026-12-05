package su.spyme.madieasy.assistant

import su.spyme.madieasy.data.model.ScheduleSubject
import kotlin.test.Test
import kotlin.test.assertEquals

class MatchTeachersTest {

    private val all = listOf(
        "Иванов Иван Иванович", "Иванова Нионила Артуровна", "Доценко Анатолий Иванович",
        "Строганов Виктор Юрьевич", "Строганов Дмитрий Викторович",
    ).map { ScheduleSubject.Teacher(it) }

    private fun names(query: String, own: List<String> = emptyList()) = matchTeachers(all, query, own).map { it.displayName }

    @Test
    fun `фамилия целиком, а не отчество или женская форма`() {
        assertEquals(listOf("Иванов Иван Иванович"), names("Иванов"))
        // Иванова нет – отчество «Иванович» всё равно хуже фамилии «Иванова».
        assertEquals(listOf("Иванова Нионила Артуровна"), matchTeachers(all.drop(1), "Иванов").map { it.displayName })
    }

    @Test
    fun `однофамильца выбирает расписание группы, без него оба`() {
        assertEquals(2, names("Строганов").size)
        assertEquals(listOf("Строганов Дмитрий Викторович"), names("Строганов", own = listOf("", "Строганов Д.В.")))
        assertEquals(listOf("Строганов Виктор Юрьевич"), names("Строганов Виктор"))
    }
}
