package su.spyme.madieasy.data.model

import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class DayEventTest {

    private fun event(id: Long, time: String, owner: String = "g:1", date: String = "2026-10-15") =
        DayEvent(id = id, owner = owner, date = date, time = time, text = "e$id")

    @Test
    fun onlyOwnersEventsOfTheDayByTime() {
        val events = listOf(
            event(1, "14:30"),
            event(2, "09:05"),
            event(3, "10:00", owner = "g:2"),
            event(4, "11:00", date = "2026-10-16"),
        )
        assertEquals(listOf(2L, 1L), events.eventsFor("g:1", LocalDate(2026, 10, 15)).map { it.id })
    }

    @Test
    fun startMinutes() {
        assertEquals(9 * 60 + 5, event(1, "09:05").startMinutes)
        assertNull(event(1, "25:00").startMinutes)
        assertNull(event(1, "").startMinutes)
    }
}
