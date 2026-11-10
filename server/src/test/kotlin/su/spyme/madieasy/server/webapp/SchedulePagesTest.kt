package su.spyme.madieasy.server.webapp

import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.encodeURLPathPart
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.Instant
import kotlinx.datetime.LocalDate
import su.spyme.madieasy.data.model.AllDayActivity
import su.spyme.madieasy.data.model.DaySchedule
import su.spyme.madieasy.data.model.ZaochLesson
import java.io.File
import kotlin.io.path.createTempDirectory
import su.spyme.madieasy.data.model.Frequency
import su.spyme.madieasy.data.model.Group
import su.spyme.madieasy.data.model.Lesson
import su.spyme.madieasy.data.model.LessonType
import su.spyme.madieasy.data.model.Teacher
import su.spyme.madieasy.data.model.TeacherDaySchedule
import su.spyme.madieasy.data.model.TeacherLesson
import su.spyme.madieasy.data.model.TeacherSchedule
import su.spyme.madieasy.data.model.WeekSchedule
import su.spyme.madieasy.server.service.ScheduleSnapshot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SchedulePagesTest {

    private val g1 = Group(1, "Z9ТЕСТ1")
    private val g2 = Group(2, "Z9ТЕСТ2")
    private val stream = Lesson("08:15 - 09:45", "Поток <b>", LessonType.LECTURE, Frequency.NUMERATOR, "534", "Тестов Т.Т.")
    private val snapshot = ScheduleSnapshot(
        mapOf(
            g1 to WeekSchedule(listOf(DaySchedule("Понедельник", listOf(
                stream,
                Lesson("09:55 - 11:25", "Практикум", LessonType.PRACTICE, Frequency.WEEKLY, "", "Двойник Д.Д."),
            )))),
            g2 to WeekSchedule(listOf(DaySchedule("Понедельник", listOf(stream)))),
        ),
        Instant.parse("2026-10-11T00:30:00Z"),
    )
    // У «Двойник Д.Д.» в справочнике однофамилец — страницы и ссылки у него нет.
    private val teachers = listOf(Teacher(7, "Тестов Т.Т."), Teacher(8, "Двойник Д.Д."), Teacher(9, "Двойник Д.Д."))

    @Test
    fun `страницы групп и преподавателей из снимка`() = testApplication {
        var current: ScheduleSnapshot? = null
        application { routing { schedulePages({ current }, { teachers }) } }
        val noRedirects = createClient { followRedirects = false }
        val path = "/raspisanie/" + g1.name.encodeURLPathPart()

        val early = client.get(path)
        assertEquals(HttpStatusCode.ServiceUnavailable, early.status)
        assertEquals("600", early.headers[HttpHeaders.RetryAfter])

        current = snapshot
        val group = client.get(path).bodyAsText()
        assertTrue("<title>Расписание Z9ТЕСТ1 МАДИ — MadiEasy</title>" in group, group)
        assertTrue("""<link rel="canonical" href="https://madieasy.ru$path">""" in group, group)
        assertTrue("Поток &lt;b&gt;" in group && "<b>Поток <b>" !in group, group)
        assertTrue("""<a href="/prepodavateli/7">Тестов Т.Т.</a>""" in group, group)
        assertTrue("Двойник Д.Д." in group && "/prepodavateli/8" !in group, group)
        assertTrue("Лекция · Числитель · ауд. 534" in group, group)
        assertTrue("/?startapp=group-1" in group, group)
        assertTrue("обновлены 11.10.2026" in group, group)

        val lower = noRedirects.get("/raspisanie/" + g1.name.lowercase().encodeURLPathPart())
        assertEquals(HttpStatusCode.MovedPermanently, lower.status)
        assertEquals(path, lower.headers[HttpHeaders.Location])
        assertEquals(HttpStatusCode.NotFound, client.get("/raspisanie/nope").status)
        assertEquals("/raspisanie", noRedirects.get("/raspisanie/").headers[HttpHeaders.Location])

        val teacher = client.get("/prepodavateli/7").bodyAsText()
        assertTrue("Тестов Т.Т. — расписание преподавателя" in teacher, teacher)
        // Поток на две группы — одна строка с обеими.
        assertEquals(1, Regex("Поток &lt;b&gt;").findAll(teacher).count(), teacher)
        assertTrue(">Z9ТЕСТ1</a>, <a href=\"/raspisanie/" in teacher, teacher)
        assertEquals(HttpStatusCode.NotFound, client.get("/prepodavateli/8").status)

        val hub = client.get("/prepodavateli").bodyAsText()
        assertTrue("/prepodavateli/7" in hub && "/prepodavateli/8" !in hub, hub)
        assertTrue(path in client.get("/raspisanie").bodyAsText())
    }

    @Test
    fun `запасное расписание преподавателя в модели API`() {
        val index = teacherIndex(snapshot, teachers)
        assertEquals(
            TeacherSchedule(listOf(TeacherDaySchedule("Понедельник", listOf(
                TeacherLesson(stream.time, listOf(g1.name, g2.name), stream.subject, stream.type, stream.frequency, stream.room),
            )))),
            index.getValue(7).toSchedule(),
        )
        assertFalse(8 in index, "однофамильца не собираем — его пары смешались бы с чужими")
    }

    @Test
    fun `sitemap — хабы, группы и преподаватели со страницами`() = runBlocking {
        assertEquals(emptyList(), schedulePagePaths({ null }, { teachers }))
        val paths = schedulePagePaths({ snapshot }, { teachers })
        assertEquals(
            listOf("/raspisanie", "/raspisanie/" + g1.name.encodeURLPathPart(), "/raspisanie/" + g2.name.encodeURLPathPart(),
                "/prepodavateli", "/prepodavateli/7"),
            paths,
        )
    }

    // Пустая группа (МАДИ «информация не найдена») и группа только с «Днём самостоятельной работы».
    private val empty = Group(3, "Z9ПУСТО")
    private val selfStudy = Group(4, "Z9САМО")
    private val zaochName = "Z9ЗТЕСТ"
    private val zaochPast = "Z9ЗПРОШЛО"
    private val withExtras = ScheduleSnapshot(
        snapshot.groups + mapOf(
            empty to WeekSchedule(emptyList()),
            selfStudy to WeekSchedule(listOf(DaySchedule("Среда", emptyList(),
                listOf(AllDayActivity("День самостоятельной работы", Frequency.NUMERATOR))))),
        ),
        snapshot.builtAt,
    )
    private val zaoch = ZaochPages(
        mapOf(zaochName to listOf(
            ZaochLesson(LocalDate(2099, 1, 12), "09:55-11:25", "Сопромат (лекция)", "Тестов Т.Т.", "541"),
            ZaochLesson(LocalDate(2000, 1, 12), "09:55-11:25", "Прошедшая пара", "", ""),
        ), zaochPast to listOf(
            ZaochLesson(LocalDate(2000, 1, 12), "09:55-11:25", "Прошедшая пара", "", ""),
        )),
        Instant.parse("2026-10-09T13:45:00Z"),
    )

    @Test
    fun `полнодневные занятия, пустые группы и заочка`() = testApplication {
        application { routing { schedulePages({ withExtras }, { teachers }, { zaoch }) } }

        val self = client.get("/raspisanie/" + selfStudy.name.encodeURLPathPart()).bodyAsText()
        assertTrue("Весь день</span><div><b>День самостоятельной работы</b><span class=\"meta\">Числитель" in self, self)
        assertTrue("noindex" !in self, self)

        val none = client.get("/raspisanie/" + empty.name.encodeURLPathPart()).bodyAsText()
        assertTrue("""<meta name="robots" content="noindex">""" in none, none)

        val z = client.get("/raspisanie/" + zaochName.encodeURLPathPart()).bodyAsText()
        assertTrue("Расписание группы Z9ЗТЕСТ (заочное отделение)" in z, z)
        assertTrue("Сопромат (лекция)" in z && "ауд. 541 · Тестов Т.Т." in z, z)
        assertTrue("Прошедшая пара" !in z, z)
        assertTrue("/?startapp=${zaochStartParam(zaochName)}" in z, z)
        assertTrue("обновлены 09.10.2026" in z, z)
        assertTrue(zaochName in client.get("/raspisanie").bodyAsText())
        assertTrue("noindex" !in z, z)

        val past = client.get("/raspisanie/" + zaochPast.encodeURLPathPart()).bodyAsText()
        assertTrue("""<meta name="robots" content="noindex">""" in past, past)
    }

    @Test
    fun `в sitemap нет пустых групп, но есть заочные`() = runBlocking {
        val paths = schedulePagePaths({ withExtras }, { teachers }, { zaoch })
        assertTrue("/raspisanie/" + selfStudy.name.encodeURLPathPart() in paths, paths.toString())
        assertTrue("/raspisanie/" + zaochName.encodeURLPathPart() in paths, paths.toString())
        assertFalse("/raspisanie/" + empty.name.encodeURLPathPart() in paths, paths.toString())
        assertFalse("/raspisanie/" + zaochPast.encodeURLPathPart() in paths, paths.toString())
    }

    @Test
    fun `заочка читается из статики, прошлогодние секции пропускаются`() {
        val dir = createTempDirectory("zaoch").toFile()
        try {
            File(dir, "index.json").writeText("""{"year":"2025 - 2026","sections":{
                "17":{"kind":"groups","year":"2026 - 2027","periods":{"1":["Z9А"]}},
                "18":{"kind":"groups","year":"2025 - 2026","periods":{"1":["Z9Б"]}}}}""")
            val row = """["Понедельник, 21.09.2026","09:55-11:25","Физика (лекция)","Тестов Т.Т.","541"]"""
            File(dir, "17_1.json").writeText("""{"Z9А":[["Дата","Время","Дисциплина","Преподаватель","Аудитория"],$row]}""")
            File(dir, "18_1.json").writeText("""{"Z9Б":[["Дата","Время","Дисциплина","Преподаватель","Аудитория"],$row]}""")
            val pages = zaochPages(dir, LocalDate(2026, 10, 12))
            assertEquals(setOf("Z9А"), pages.groups.keys)
            assertEquals("Физика (лекция)", pages.groups.getValue("Z9А").single().subject)
        } finally {
            dir.deleteRecursively()
        }
    }
}
