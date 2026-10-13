package su.spyme.madieasy.data.model

import kotlin.test.Test
import kotlin.test.assertEquals

class RoomOccupancyTest {

    private fun lesson(time: String, subject: String, room: String, type: LessonType = LessonType.LECTURE,
                       freq: Frequency = Frequency.WEEKLY) = Lesson(time, subject, type, freq, room, "")

    private val schedules = mapOf(
        "2бИВТ2" to WeekSchedule(listOf(DaySchedule("Вторник", listOf(
            lesson("13:55 - 15:25", "Электроника", "534"),
            lesson("08:15 - 09:45", "Программирование", "617л, 618л", LessonType.PRACTICE, Frequency.DENOMINATOR),
        )))),
        "2бИВТ10" to WeekSchedule(listOf(DaySchedule("Вторник", listOf(
            lesson("13:55 - 15:25", "Электроника", "534"),
        )))),
        "2бИВТ1" to WeekSchedule(listOf(DaySchedule("Понедельник", listOf(
            lesson("13:55 - 15:25", "Электроника", "534", LessonType.LAB),
        )))),
    )

    private fun roomOf(occ: List<RoomOccupancy>, room: String) = occ.single { it.room == room }.slots

    @Test
    fun streamLectureIsOneSlotWithAllGroupsInNaturalOrder() {
        val tuesday = roomOf(buildRoomOccupancy(schedules), "534").single { it.day == 1 }
        assertEquals(listOf("2бИВТ2", "2бИВТ10"), tuesday.groups)
    }

    @Test
    fun sameSubjectOnAnotherDayIsAnotherSlot() {
        val slots = roomOf(buildRoomOccupancy(schedules), "534")
        assertEquals(setOf(0, 1), slots.map { it.day }.toSet())
        assertEquals(listOf("2бИВТ1"), slots.single { it.day == 0 }.groups)
    }

    @Test
    fun lessonInSeveralRoomsOccupiesEachOfThem() {
        val occ = buildRoomOccupancy(schedules)
        for (room in listOf("617л", "618л")) {
            val slot = roomOf(occ, room).single()
            assertEquals(Frequency.DENOMINATOR, slot.frequency, room)
            assertEquals(listOf("2бИВТ2"), slot.groups, room)
        }
    }

    @Test
    fun roomsAreSortedNaturally() {
        val one = mapOf("Г" to WeekSchedule(listOf(DaySchedule("Вторник", listOf(
            lesson("08:15 - 09:45", "А", "1006л"),
            lesson("08:15 - 09:45", "А", "617л"),
            lesson("08:15 - 09:45", "А", "99"),
        )))))
        assertEquals(listOf("99", "617л", "1006л"), buildRoomOccupancy(one).map { it.room })
    }

    @Test
    fun slotsAreSortedByDayThenStartTime() {
        val one = mapOf("Г" to WeekSchedule(listOf(
            DaySchedule("Вторник", listOf(
                lesson("10:40 - 12:10", "Б", "100"),
                lesson("9:00 - 10:30", "А", "100"),
            )),
            DaySchedule("Понедельник", listOf(lesson("13:55 - 15:25", "В", "100"))),
        )))
        assertEquals(listOf("В", "А", "Б"), roomOf(buildRoomOccupancy(one), "100").map { it.subject })
    }

    private val rooms = listOf("1617л", "617л2", "617л", "акт.з.").map { RoomOccupancy(it, emptyList()) }

    @Test
    fun searchIgnoresCaseAndDots() {
        assertEquals(listOf("акт.з."), rooms.searchRooms("АКТ З", 10).map { it.room })
    }

    @Test
    fun searchRanksExactThenPrefixThenSubstring() {
        assertEquals(listOf("617л", "617л2", "1617л"), rooms.searchRooms("617л", 10).map { it.room })
    }

    @Test
    fun searchPutsPreferredRoomsFirst() {
        assertEquals(
            listOf("1617л", "617л", "617л2"),
            rooms.searchRooms("617л", 10, preferred = setOf("1617л")).map { it.room },
        )
    }
}

