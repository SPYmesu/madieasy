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

    @Test
    fun namesakesAreNotGuessed() {
        val namesakes = mergeTeachers(listOf(Teacher(101, "Иванов И.И."), Teacher(205, "Иванов И.И.")), emptyList())
        assertNull(findTeacher(namesakes, "Иванов И.И."))
    }

    @Test
    fun fullNameFromDirectoryReplacesShortOne() {
        val names = mapOf(normalizeTeacherKey("Очный Олег Олегович") to "Очный Олег Олегович")
        val withNames = mergeTeachers(listOf(Teacher(8, "Очный О.О."), Teacher(9, "Краткий К.К.")), emptyList(), names)
        val full = withNames.first { it.fullTimeId == 8 }
        assertEquals("Очный Олег Олегович", full.displayName)
        // Расписание грузится по короткому имени из списка МАДИ.
        assertEquals("Очный О.О.", full.fullTimeName)
        // Нет в словаре (или словарь не загрузился) — короткое имя.
        assertEquals("Краткий К.К.", withNames.first { it.fullTimeId == 9 }.displayName)
        assertEquals(full, findTeacher(withNames, "Очный О.О."))
    }

    @Test
    fun yoAndYeGiveTheSameKey() {
        assertEquals(normalizeTeacherKey("Подберезкин А.А."), normalizeTeacherKey("Подберёзкин Александр Александрович"))
    }
}
