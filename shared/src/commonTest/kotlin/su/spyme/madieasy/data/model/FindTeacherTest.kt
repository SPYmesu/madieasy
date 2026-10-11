package su.spyme.madieasy.data.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class FindTeacherTest {

    private val merged = mergeTeachers(
        listOf(Teacher(7, "Тестов Т.Т."), Teacher(8, "Очный О.О.")),
        listOf("Тестов Тест Тестович (Z9 Кафедра)", "Заочный Зиновий Зиновьевич (Z9 Кафедра)"),
    )

    @Test
    fun shortAndFullNameFindTheSameMergedTeacher() {
        val fromFullTime = findTeacher(merged, "Тестов Т.Т.")
        assertEquals(fromFullTime, findTeacher(merged, "Тестов Тест Тестович (Z9 Кафедра)"))
        assertEquals(7, fromFullTime?.fullTimeId)
        assertEquals("Тестов Тест Тестович (Z9 Кафедра)", fromFullTime?.extramuralKey)
    }

    @Test
    fun extramuralOnlyTeacherIsFound() {
        val t = findTeacher(merged, "Заочный Зиновий Зиновьевич (Z9 Кафедра)")
        assertEquals(null, t?.fullTimeId)
        assertEquals("Заочный Зиновий Зиновьевич", t?.displayName)
    }

    @Test
    fun unknownNameIsNull() {
        assertNull(findTeacher(merged, "Нетакого Н.Н."))
    }
}
