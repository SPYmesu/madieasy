package su.spyme.madieasy.server.notifications

import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.request.receiveText
import io.ktor.server.response.respondText
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.put
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import kotlinx.datetime.Instant
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import su.spyme.madieasy.data.model.DaySchedule
import su.spyme.madieasy.data.model.Frequency
import su.spyme.madieasy.data.model.Lesson
import su.spyme.madieasy.data.model.LessonType
import su.spyme.madieasy.data.model.NotificationSettings
import su.spyme.madieasy.data.model.WeekSchedule
import su.spyme.madieasy.data.model.WeekType
import su.spyme.madieasy.data.notification.PlannedNotification
import java.net.URLEncoder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class NotificationsTest {

    private val token = "123456:Z9_TEST_NONEXISTENT"
    private val now = Instant.parse("2026-10-12T10:00:00Z")

    /** initData, подписанный так же, как его подписывает Telegram. */
    private fun signed(fields: Map<String, String>, botToken: String = token): String {
        val check = fields.toSortedMap().entries.joinToString("\n") { "${it.key}=${it.value}" }
        val secret = InitData.hmac("WebAppData".toByteArray(), botToken.toByteArray())
        val hash = InitData.hmac(secret, check.toByteArray()).joinToString("") { "%02x".format(it) }
        return (fields + ("hash" to hash)).entries.joinToString("&") { "${it.key}=${URLEncoder.encode(it.value, Charsets.UTF_8)}" }
    }

    private val fields = mapOf(
        "auth_date" to (now.epochSeconds - 60).toString(),
        "query_id" to "Z9_TEST",
        "user" to """{"id":42,"first_name":"__SMOKE__"}""",
    )

    @Test
    fun `подписанный initData даёт id пользователя`() {
        assertEquals(42L, InitData.verify(signed(fields), token, now))
    }

    @Test
    fun `чужой токен, подмена и старая подпись не проходят`() {
        assertNull(InitData.verify(signed(fields, "999:Z9_OTHER"), token, now))
        assertNull(InitData.verify(signed(fields).replace("%22id%22%3A42", "%22id%22%3A43"), token, now))
        assertNull(InitData.verify(signed(fields + ("auth_date" to (now.epochSeconds - 2 * 86400).toString())), token, now))
        assertNull(InitData.verify("", token, now))
    }

    // Понедельник 12 октября: пара 09:55, первая в день.
    private val schedule = WeekSchedule(listOf(DaySchedule("Понедельник", listOf(
        Lesson("09:55 - 11:25", "Физика <лаб>", LessonType.LAB, Frequency.WEEKLY, "", "Тестов Т.Т."),
    ))))
    private val settings = NotificationSettings(firstLessonEnabled = true, firstLessonMinutes = 30)
    private fun moscow(h: Int, m: Int, s: Int = 0) = LocalDateTime(2026, 10, 12, h, m, s).toInstant(TimeZone.of("Europe/Moscow"))

    @Test
    fun `уведомление уходит в свою минуту и не раньше`() {
        fun due(at: Instant) = dueNotifications(schedule, WeekType.UNKNOWN, emptyList(), null, settings, at)
        assertEquals(1, due(moscow(9, 25)).size)
        // Тик опоздал на полминуты — уведомление ещё в окне.
        assertEquals(1, due(moscow(9, 25, 30)).size)
        assertTrue(due(moscow(9, 24)).isEmpty())
        assertTrue(due(moscow(9, 27)).isEmpty())
    }

    @Test
    fun `текст экранирован, пустая аудитория без хвоста`() {
        assertEquals("🔔 <b>Физика &lt;лаб&gt;</b>\n09:55 - 11:25", notificationText(PlannedNotification("Физика <лаб>", "09:55 - 11:25 · ", 0)))
    }

    @Test
    fun `без подписи настройки не отдаются`() = testApplication {
        val unused = createClient { }
        application { routing { notificationRoutes(NotificationStore("jdbc:invalid", "", ""), token, null, unused) } }
        assertEquals(HttpStatusCode.Unauthorized, client.get("/api/notifications/me").status)
        assertEquals(HttpStatusCode.Unauthorized, client.get("/api/notifications/me") { header(INIT_DATA_HEADER, "hash=00") }.status)
    }

    @Test
    fun `копия пересылает запрос на основном сервере вместе с initData`() = testApplication {
        externalServices {
            hosts("https://upstream.test") {
                routing {
                    get("/api/notifications/me") { call.respondText("""{"echo":"${call.request.headers[INIT_DATA_HEADER]}"}""") }
                    put("/api/notifications/me") { call.respondText(call.receiveText(), status = HttpStatusCode.Accepted) }
                    delete("/api/notifications/me") { call.respondText("", status = HttpStatusCode.NoContent) }
                }
            }
        }
        val upstreamClient = createClient { }
        application { routing { notificationRoutes(null, null, "https://upstream.test", upstreamClient) } }

        assertEquals("""{"echo":"Z9_INIT"}""", client.get("/api/notifications/me") { header(INIT_DATA_HEADER, "Z9_INIT") }.bodyAsText())
        val put = client.put("/api/notifications/me") { contentType(ContentType.Application.Json); setBody("""{"x":1}""") }
        assertEquals(HttpStatusCode.Accepted, put.status)
        assertEquals("""{"x":1}""", put.bodyAsText())
        assertEquals(HttpStatusCode.NoContent, client.delete("/api/notifications/me").status)
    }
}
