package su.spyme.madieasy.ui.navigation

import su.spyme.madieasy.data.model.Frequency
import su.spyme.madieasy.data.model.Lesson
import su.spyme.madieasy.data.model.LessonType
import kotlin.test.Test
import kotlin.test.assertEquals

class NavigationHelpersTest {

    private fun lesson(time: String, room: String) =
        Lesson(time, "Предмет", LessonType.LECTURE, Frequency.WEEKLY, room, "")

    @Test
    fun `ведёт из кабинета прошлой пары`() {
        val day = listOf(lesson("08:15 - 09:45", "214"), lesson("09:55 - 11:25", "534"))
        assertEquals("214", pickNavFromForLesson(day[1], day, 1))
    }

    @Test
    fun `пара в том же кабинете — от главного входа`() {
        val day = listOf(lesson("08:15 - 09:45", "534л"), lesson("09:55 - 11:25", "534Л, 535л"))
        assertEquals(DEFAULT_NAV_FROM, pickNavFromForLesson(day[1], day, 1))
    }

    @Test
    fun `после длинного перерыва — от главного входа`() {
        val day = listOf(lesson("08:15 - 09:45", "214"), lesson("11:35 - 13:05", "534"))
        assertEquals(DEFAULT_NAV_FROM, pickNavFromForLesson(day[1], day, 1))
    }

    @Test
    fun `своё событие — из кабинета пары, закончившейся до него`() {
        val day = listOf(lesson("08:15 - 09:45", "214"), lesson("09:55 - 11:25", "534"))
        // В 10:15 идёт вторая пара — отправная точка всё равно первая, закончившаяся раньше.
        assertEquals("214", pickNavFromForEvent(10 * 60 + 15, "301", day))
        assertEquals("534", pickNavFromForEvent(11 * 60 + 40, "301", day))
        assertEquals(DEFAULT_NAV_FROM, pickNavFromForEvent(8 * 60, "301", day))
    }

    @Test
    fun `адрес из мостика webapp становится экраном навигатора`() {
        assertEquals(
            NavigationRoute(from = "main-entrance-glk", to = "913н"),
            parseNavHash("#/nav?from=main-entrance-glk&to=913%D0%BD"),
        )
        assertEquals(NavigationRoute(building = "lab"), parseNavHash("#/nav?building=lab"))
        assertEquals(null, parseNavHash("#/settings"))
    }
}
