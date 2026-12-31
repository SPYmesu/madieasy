package su.spyme.madieasy.server.service

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respondOk
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDate
import kotlinx.serialization.serializer
import su.spyme.madieasy.data.model.AcademicCalendar
import su.spyme.madieasy.data.model.AcademicTerm
import su.spyme.madieasy.data.model.AcademicYearOption
import su.spyme.madieasy.data.model.CalendarMeta
import su.spyme.madieasy.data.model.CalendarSelection
import su.spyme.madieasy.data.model.CalendarSelectors
import su.spyme.madieasy.data.model.DaySchedule
import su.spyme.madieasy.data.model.ExamScheduleState
import su.spyme.madieasy.data.model.Group
import su.spyme.madieasy.data.model.SpecialtyOption
import su.spyme.madieasy.data.model.StudyForm
import su.spyme.madieasy.data.model.Teacher
import su.spyme.madieasy.data.model.WeekCalendarEntry
import su.spyme.madieasy.data.model.WeekSchedule
import su.spyme.madieasy.data.model.WeekType
import su.spyme.madieasy.data.model.fallbackWeekType
import su.spyme.madieasy.data.model.madiToday
import su.spyme.madieasy.data.network.MadiApi
import su.spyme.madieasy.data.network.MadiApiException
import su.spyme.madieasy.server.cache.CacheService
import su.spyme.madieasy.server.offlineMadi
import su.spyme.madieasy.server.seed
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.hours

// МАДИ в этих тестах недоступен: любой сетевой запрос кончился бы исключением,
// поэтому пустой ответ доказывает, что запроса не было.
class MadiServiceTest {

    @Test
    fun `выдуманный id группы не уходит в МАДИ`() = runBlocking {
        val cache = CacheService(SimpleMeterRegistry())
        cache.seed("groups", listOf(Group(1, "1бАС1")))
        cache.seed("schedule:1:1бАС1", WeekSchedule(days = emptyList()))
        val madi = offlineMadi(cache)

        assertNull(madi.currentGroup(999_999, null))
        assertEquals(WeekSchedule(days = emptyList()), madi.getSchedule(madi.currentGroup(1, null)!!))
    }

    @Test
    fun `группу находим по имени, даже если её id уже у другой`() = runBlocking<Unit> {
        val cache = CacheService(SimpleMeterRegistry())
        cache.seed("groups", listOf(Group(1, "Z9_NEW"), Group(9, "Z9_MINE")))
        val madi = offlineMadi(cache)

        assertEquals(Group(9, "Z9_MINE"), madi.currentGroup(1, "Z9_MINE"))
        assertEquals(Group(9, "Z9_MINE"), madi.currentGroup(9, "Z9_MINE"))
        assertNull(madi.currentGroup(1, "Z9_GONE"))
        // Имени нет или его ещё не узнали – верим id.
        for (name in listOf(null, "", "#1")) assertEquals(Group(1, "Z9_NEW"), madi.currentGroup(1, name))
        // Справочник недоступен: безымянный id берём как есть, а имя сверить не с чем.
        assertEquals(Group(1, ""), offlineMadi().currentGroup(1, "#1"))
        assertFailsWith<MadiApiException> { offlineMadi().currentGroup(1, "Z9_MINE") }
    }

    @Test
    fun `страница техработ не затирает тип и календарь недель, поднятые с диска после перезапуска`() = runBlocking {
        val file = File.createTempFile("cache", ".json")
        val entry = WeekCalendarEntry(1, 9, 7, 9, WeekType.NUMERATOR)
        CacheService(SimpleMeterRegistry()).apply {
            getOrLoad(weekTypeCacheKey(), 1.hours, serializer()) { WeekType.NUMERATOR }
            getOrLoad("weekCalendar", 1.hours, serializer()) { listOf(entry) }
            save(file)
        }
        // Прошло два часа: запись протухла, сервер перезапустили, МАДИ отвечает заглушкой с кодом 200.
        val cache = CacheService(SimpleMeterRegistry()) { System.currentTimeMillis() + 2 * 3600 * 1000 }
        cache.load(file)
        file.delete()
        val madi = MadiService(MadiApi(HttpClient(MockEngine { respondOk("<html>Техработы</html>") })), cache, SimpleMeterRegistry())

        repeat(2) {
            assertEquals(WeekType.NUMERATOR, madi.getWeekType())
            assertEquals(listOf(entry), madi.getWeekCalendar())
        }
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

    @Test
    fun `тип недели неизвестен – напоминания получают расчётный, а клиенты честный ответ`() = runBlocking<Unit> {
        assertEquals(fallbackWeekType(madiToday()), offlineMadi().weekTypeOrFallback())
        assertFailsWith<MadiApiException> { offlineMadi().getWeekType() }
    }

    @Test
    fun `пустой календарь недель живёт в кэше недолго, а не 12 часов`() = runBlocking {
        var asked = 0
        var time = 0L
        val api = MadiApi(HttpClient(MockEngine { asked++; respondOk("<html>Техработы</html>") }))
        val madi = MadiService(api, CacheService(SimpleMeterRegistry()) { time }, SimpleMeterRegistry())
        repeat(2) { assertEquals(emptyList(), madi.getWeekCalendar()) }
        assertEquals(1, asked)
        time += CacheService.EMPTY_TTL.inWholeMilliseconds
        madi.getWeekCalendar()
        assertEquals(2, asked)
    }

    @Test
    fun `страница техработ не прячет график группы`() = runBlocking {
        var time = 0L
        val cache = CacheService(SimpleMeterRegistry()) { time }
        val selection = CalendarSelection(levelId = 2, yearId = 1, formId = 1, specialtyId = 1, courseNo = 1)
        val known = AcademicCalendar(CalendarMeta("Z9", "", "", "", 1, null, null), emptyList(), emptyList())
        cache.seed("groupCalendar:Z9", listOf(selection))
        cache.seed("calendarSelectors:2", CalendarSelectors(listOf(AcademicYearOption(1, "Z9")), listOf(StudyForm.DAY), listOf(SpecialtyOption(1, "Z9")), listOf(1)))
        cache.seed("calendar:2:1:1:1:1", known)
        time += 13.hours.inWholeMilliseconds
        val madi = MadiService(MadiApi(HttpClient(MockEngine { respondOk("<html>Техработы</html>") })), cache, SimpleMeterRegistry())
        repeat(2) { assertEquals(known, madi.getGroupCalendar("Z9")) }
    }

    @Test
    fun `страница техработ не стирает экзамены преподавателя, а прямой ответ об их отсутствии – стирает`() = runBlocking {
        var time = 0L
        val cache = CacheService(SimpleMeterRegistry()) { time }
        cache.getOrLoad("teachers", 1000.hours) { MadiService.TeacherDirectory(listOf(Teacher(1, "Z9_TEST_NONEXISTENT")), AcademicTerm(1, 1)) }
        val known = ExamScheduleState.NotYet(LocalDate(2026, 12, 15))
        cache.seed<ExamScheduleState>("teacherExams:1:1:1", known)
        var page = "<html>Техработы</html>"
        val madi = MadiService(MadiApi(HttpClient(MockEngine { respondOk(page) })), cache, SimpleMeterRegistry())

        time += 24.hours.inWholeMilliseconds
        assertEquals(known, madi.getTeacherExams(1))
        page = "Информация не найдена"
        time += CacheService.EMPTY_TTL.inWholeMilliseconds
        assertEquals(ExamScheduleState.NoData, madi.getTeacherExams(1))
    }

    @Test
    fun `страница техработ не стирает известное расписание группы`() = runBlocking {
        var time = 0L
        val cache = CacheService(SimpleMeterRegistry()) { time }
        val known = WeekSchedule(listOf(DaySchedule("Понедельник", emptyList())))
        cache.seed("schedule:1:Z9", known)
        // Давно не спрашивали: первый же пустой ответ его всё равно не стирает.
        time += 240.hours.inWholeMilliseconds
        val madi = MadiService(MadiApi(HttpClient(MockEngine { respondOk("<html>Техработы</html>") })), cache, SimpleMeterRegistry())
        assertEquals(known, madi.getSchedule(Group(1, "Z9")))
        // Пусто третий день подряд – расписание сняли: напоминаний по нему быть не должно.
        time += CacheService.EMPTY_GRACE.inWholeMilliseconds
        madi.getSchedule(Group(1, "Z9"))
        assertEquals(WeekSchedule(emptyList()), madi.getSchedule(Group(1, "Z9")))
    }
}
