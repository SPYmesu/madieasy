package su.spyme.madieasy.server.service

import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import kotlinx.coroutines.runBlocking
import su.spyme.madieasy.data.model.AcademicYearOption
import su.spyme.madieasy.data.model.CalendarSelection
import su.spyme.madieasy.data.model.CalendarSelectors
import su.spyme.madieasy.data.model.Group
import su.spyme.madieasy.data.model.SpecialtyOption
import su.spyme.madieasy.data.model.StudyForm
import su.spyme.madieasy.data.model.WeekSchedule
import su.spyme.madieasy.server.cache.CacheService
import su.spyme.madieasy.server.offlineMadi
import su.spyme.madieasy.server.seed
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

// МАДИ в этих тестах недоступен: любой сетевой запрос кончился бы исключением,
// поэтому пустой ответ доказывает, что запроса не было.
class MadiServiceTest {

    @Test
    fun `выдуманный id группы не уходит в МАДИ`() = runBlocking {
        val cache = CacheService(SimpleMeterRegistry())
        cache.seed("groups", listOf(Group(1, "1бАС1")))
        cache.seed("schedule:1:1бАС1", WeekSchedule(days = emptyList()))
        val madi = offlineMadi(cache)

        assertTrue(madi.getSchedule(999_999).days.isEmpty())
        assertEquals(WeekSchedule(days = emptyList()), madi.getSchedule(1))
    }

    @Test
    fun `группу находим по имени, даже если её id уже у другой`() = runBlocking {
        val cache = CacheService(SimpleMeterRegistry())
        cache.seed("groups", listOf(Group(1, "Z9_NEW"), Group(9, "Z9_MINE")))
        val madi = offlineMadi(cache)

        assertEquals(9, madi.currentGroupId(1, "Z9_MINE"))
        assertEquals(9, madi.currentGroupId(9, "Z9_MINE"))
        assertNull(madi.currentGroupId(1, "Z9_GONE"))
        // Имени нет или его ещё не узнали – верим id.
        for (name in listOf(null, "", "#1")) assertEquals(1, madi.currentGroupId(1, name))
        // Справочник недоступен.
        assertEquals(1, offlineMadi().currentGroupId(1, "Z9_MINE"))
    }

    @Test
    fun `выдуманный выбор графика не уходит в МАДИ`() = runBlocking {
        val cache = CacheService(SimpleMeterRegistry())
        cache.seed(
            "calendarSelectors:2",
            CalendarSelectors(
                years = listOf(AcademicYearOption(25, "2025-2026")),
                forms = listOf(StudyForm.DAY),
                specialties = listOf(SpecialtyOption(7, "Спец")),
                courses = listOf(1),
            ),
        )
        val madi = offlineMadi(cache)

        assertNull(madi.getCalendar(CalendarSelection(levelId = 2, yearId = 99, formId = 1, specialtyId = 7, courseNo = 1)))
        assertNull(madi.getCalendar(CalendarSelection(levelId = 42, yearId = 25, formId = 1, specialtyId = 7, courseNo = 1)))
    }
}
