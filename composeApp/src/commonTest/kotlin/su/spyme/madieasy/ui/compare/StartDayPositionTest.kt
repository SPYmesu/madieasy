package su.spyme.madieasy.ui.compare

import kotlin.test.Test
import kotlin.test.assertEquals

class StartDayPositionTest {
    private val monWedFri = listOf(0, 2, 4)

    @Test
    fun opensTodayOrNextDayWithLessons() {
        assertEquals(1, startDayPosition(monWedFri, today = 2))
        assertEquals(2, startDayPosition(monWedFri, today = 3))
    }

    @Test
    fun opensFromTheTopWhenNothingIsLeftThisWeek() {
        assertEquals(0, startDayPosition(monWedFri, today = 6))
        assertEquals(0, startDayPosition(emptyList(), today = 1))
    }
}
