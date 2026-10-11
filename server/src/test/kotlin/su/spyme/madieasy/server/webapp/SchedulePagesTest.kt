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
import su.spyme.madieasy.data.model.DaySchedule
import su.spyme.madieasy.data.model.Frequency
import su.spyme.madieasy.data.model.Group
import su.spyme.madieasy.data.model.Lesson
import su.spyme.madieasy.data.model.LessonType
import su.spyme.madieasy.data.model.Teacher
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
    fun `sitemap — хабы, группы и преподаватели со страницами`() = runBlocking {
        assertEquals(emptyList(), schedulePagePaths({ null }, { teachers }))
        val paths = schedulePagePaths({ snapshot }, { teachers })
        assertEquals(
            listOf("/raspisanie", "/raspisanie/" + g1.name.encodeURLPathPart(), "/raspisanie/" + g2.name.encodeURLPathPart(),
                "/prepodavateli", "/prepodavateli/7"),
            paths,
        )
        assertFalse(paths.any { "8" in it.substringAfterLast('/') })
    }
}
