package su.spyme.madieasy.ui.navigation

import su.spyme.madieasy.data.model.Frequency
import su.spyme.madieasy.data.model.Lesson
import su.spyme.madieasy.data.model.LessonType
import su.spyme.madieasy.data.link.ShareLink
import su.spyme.madieasy.data.link.url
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
    fun `адрес из мостика webapp становится нативным экраном`() {
        assertEquals(
            NavigationRoute(from = "main-entrance-glk", to = "913н"),
            parseBridgeHash("#/nav?from=main-entrance-glk&to=913%D0%BD"),
        )
        assertEquals(NavigationRoute(building = "lab"), parseBridgeHash("#/nav?building=lab"))
        // Так собирает адрес teacherHref: URLSearchParams кодирует пробел плюсом.
        assertEquals(
            TeacherScheduleRoute(displayName = "Иванов Иван Иванович", fullTimeId = 42, fullTimeName = "Иванов И.И."),
            parseBridgeHash("#/settings/teacher/42?name=%D0%98%D0%B2%D0%B0%D0%BD%D0%BE%D0%B2+%D0%98%D0%B2%D0%B0%D0%BD+%D0%98%D0%B2%D0%B0%D0%BD%D0%BE%D0%B2%D0%B8%D1%87&ftName=%D0%98%D0%B2%D0%B0%D0%BD%D0%BE%D0%B2+%D0%98.%D0%98."),
        )
        assertEquals(
            TeacherScheduleRoute(displayName = "Z9", extramuralKey = "Z9 (Кафедра)"),
            parseBridgeHash("#/settings/teacher/_?name=Z9&exKey=Z9+%28%D0%9A%D0%B0%D1%84%D0%B5%D0%B4%D1%80%D0%B0%29"),
        )
        assertEquals(MaterialsRoute("Кафедра"), parseBridgeHash("#/materials?kafedra=%D0%9A%D0%B0%D1%84%D0%B5%D0%B4%D1%80%D0%B0"))
        assertEquals(TeacherSearchRoute("x"), parseBridgeHash("#/settings/teacher-search?query=x"))
        assertEquals(RoomSearchRoute, parseBridgeHash("#/settings/room"))
        // Корни вкладок – переключение вкладки; главная и выбор группы – остаёмся на месте.
        assertEquals(SettingsRoute, parseBridgeHash("#/settings"))
        assertEquals(ScheduleRoute, parseBridgeHash("#/schedule"))
        assertEquals(null, parseBridgeHash("#/groups"))
        assertEquals(null, parseBridgeHash("#/"))
        // Экрана нет в приложении – та же страница webapp в WebView.
        assertEquals(WebPageRoute("#/news/winter?x=1"), parseBridgeHash("#/news/winter?x=1"))
    }

    @Test
    fun `ссылка на сайт открывает нативный экран`() {
        assertEquals(
            NavigationRoute(from = "main-entrance-glk", to = "913н"),
            parseAppLink("https://madieasy.ru/?from=main-entrance-glk&to=913%D0%BD&ref=nav-qr"),
        )
        // Короткие ссылки «Поделиться» (ShareLink.kt); преподавателя App.kt ищет по справочнику.
        assertEquals(
            NavigationRoute(from = "room-101-glk", to = "Актовый"),
            parseAppLink(ShareLink.Route("room-101-glk", "Актовый").url()),
        )
        assertEquals(NavigationRoute(to = "913н"), parseAppLink(ShareLink.Route("", "913н").url() + "?utm=x"))
        assertEquals(ShareLink.Teacher(42, null), parseAppLink(ShareLink.Teacher.of(42, null).url()))
        assertEquals(WebPageRoute("#/kb/123"), parseAppLink(ShareLink.Kb(123).url()))
        assertEquals(null, parseAppLink("https://madieasy.ru/link/kb/BHtpRDt"))
        assertEquals(null, parseAppLink("https://madieasy.ru/link/kb/BHtpRDt?kb=123"))
        // Путь ссылки – только сам путь, не `/link/…` из квери адреса без пути.
        assertEquals(null, parseAppLink("https://madieasy.ru?x=/link/kb/BHtpRDs"))
        // Старые длинные ссылки уже разосланы и напечатаны в QR.
        assertEquals(
            TeacherScheduleRoute(displayName = "Z9", extramuralKey = "Z9 (Кафедра)"),
            parseAppLink("https://madieasy.ru/?teacher=_&name=Z9&exKey=Z9+%28%D0%9A%D0%B0%D1%84%D0%B5%D0%B4%D1%80%D0%B0%29&ref=teacher-share"),
        )
        assertEquals(NavigationRoute(building = "lab"), parseAppLink("https://madieasy.ru/?native=0#/nav?building=lab"))
        // Вопрос базы знаний (старая `/?kb=`) – страница webapp.
        assertEquals(WebPageRoute("#/kb/123"), parseAppLink("https://madieasy.ru/?kb=123&ref=kb-share"))
        assertEquals(null, parseAppLink("https://madieasy.ru/?kb=../x"))
        assertEquals(null, parseAppLink("https://madieasy.ru/"))
        assertEquals(null, parseAppLink("https://evil.example/?from=a&to=b"))
    }
}
