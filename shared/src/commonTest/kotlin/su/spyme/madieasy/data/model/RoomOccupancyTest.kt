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

    @Test
    fun streamLectureIsOneSlotWithAllGroups() {
        val occ = buildRoomOccupancy(schedules)
        assertEquals(listOf("534", "617л", "618л"), occ.map { it.room })
        val room534 = occ.first().slots
        assertEquals(listOf(0, 1), room534.map { it.day })
        assertEquals(listOf("2бИВТ2", "2бИВТ10"), room534[1].groups)
        assertEquals(Frequency.DENOMINATOR, occ[1].slots.single().frequency)
    }

    @Test
    fun searchIgnoresCaseDotsAndPutsOwnRoomsFirst() {
        val occ = listOf("акт.з.", "1617л", "617л", "6170").map { RoomOccupancy(it, emptyList()) }
        assertEquals(listOf("акт.з."), occ.searchRooms("АКТ З", 10).map { it.room })
        assertEquals(listOf("617л", "6170", "1617л"), occ.searchRooms("617", 10).map { it.room })
        assertEquals(listOf("1617л", "617л", "6170"), occ.searchRooms("617", 10, preferred = setOf("1617л")).map { it.room })
    }
}
