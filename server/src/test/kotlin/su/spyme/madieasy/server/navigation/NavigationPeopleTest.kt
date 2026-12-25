package su.spyme.madieasy.server.navigation

import kotlinx.datetime.Instant
import kotlinx.datetime.LocalDateTime
import su.spyme.madieasy.data.model.DaySchedule
import su.spyme.madieasy.data.model.Frequency
import su.spyme.madieasy.data.model.Group
import su.spyme.madieasy.data.model.Lesson
import su.spyme.madieasy.data.model.LessonType
import su.spyme.madieasy.data.model.Teacher
import su.spyme.madieasy.data.model.WeekSchedule
import su.spyme.madieasy.data.model.WeekType
import su.spyme.madieasy.server.navigation.model.Occupant
import su.spyme.madieasy.server.service.ScheduleSnapshot
import kotlin.test.Test
import kotlin.test.assertEquals

/** Поиск человека: кабинет кафедры и кабинет пары, которая идёт сейчас. */
class NavigationPeopleTest {

    private val service = NavigationService.fromClasspath("nav-fixture")

    // Понедельник, 2026-10-12, 10:00 – числитель.
    private val monday = LocalDateTime(2026, 10, 12, 10, 0)
    private val snapshot = ScheduleSnapshot(
        mapOf(
            Group(1, "Z9ТЕСТ1") to WeekSchedule(
                listOf(
                    DaySchedule(
                        "Понедельник",
                        listOf(Lesson("09:55 - 11:25", "Физика", LessonType.LECTURE, Frequency.NUMERATOR, "103", "Тестов П.И.")),
                    ),
                ),
            ),
        ),
        Instant.parse("2026-10-11T00:30:00Z"),
    )
    private val teachers = listOf(Teacher(7, "Тестов П.И."))

    @Test
    fun `по фамилии находится кабинет кафедры`() {
        val found = service.search("тестов").filter { it.person != null }
        assertEquals(listOf("room-102-glk"), found.map { it.id })
        assertEquals("Тестов Пётр Иванович", found.single().person)
        assertEquals("Кафедра «__SMOKE__»", found.single().personNote)
        assertEquals("office", found.single().personReason)
        assertEquals(emptyList(), service.search("те").filter { it.person != null })
        // Как в расписании – фамилия с инициалами.
        assertEquals(listOf("room-102-glk"), service.search("Тестов П.И.").filter { it.person != null }.map { it.id })
    }

    @Test
    fun `идущая пара даёт кабинет now перед кабинетом кафедры`() {
        val now = schedulePeople(teachers, snapshot, WeekType.NUMERATOR, monday)
        val found = service.search("Тестов Пётр", schedule = now).filter { it.person != null }
        assertEquals(listOf("now" to "room-103-glk", "office" to "room-102-glk"), found.map { it.personReason!! to it.id })

        // Перерыв: пары нет – остаётся только кабинет кафедры.
        val later = schedulePeople(teachers, snapshot, WeekType.NUMERATOR, LocalDateTime(2026, 10, 12, 12, 0))
        assertEquals(listOf("office"), service.search("тестов", schedule = later).mapNotNull { it.personReason })
    }

    @Test
    fun `пару не приписываем, если неделя неизвестна или у преподавателя есть двойник`() {
        val unknownWeek = schedulePeople(teachers, snapshot, WeekType.UNKNOWN, monday)
        assertEquals(listOf("office"), service.search("тестов", schedule = unknownWeek).mapNotNull { it.personReason })

        val twins = schedulePeople(teachers + Teacher(8, "Тестов П. И."), snapshot, WeekType.NUMERATOR, monday)
        assertEquals(listOf("office"), service.search("тестов", schedule = twins).mapNotNull { it.personReason })
    }

    @Test
    fun `кабинет знает, кто в нём сидит, а без room-types берёт его кафедру`() {
        val room = service.roomInfo("room-103-glk")!!.room
        assertEquals(listOf(Occupant("Z9_TEST_NONEXISTENT Иван Иванович", "Зав. кафедрой", "Кафедра «__SMOKE__»")), room.occupants)
        assertEquals("Кафедра «__SMOKE__»", room.unit)
        // Запись room-types.json главнее.
        assertEquals("Кафедра «Тест»", service.roomInfo("room-102-glk")!!.room.unit)
    }

    @Test
    fun `человек из двух кафедр с ё и е в имени сидит в кабинете один раз`() {
        val here = service.roomInfo("room-102-glk")!!.room.occupants
        assertEquals(listOf(Occupant("Ёлкина Алёна Петровна", "Зав. лабораторией", "Кафедра «__SMOKE__»")), here)
    }
}
