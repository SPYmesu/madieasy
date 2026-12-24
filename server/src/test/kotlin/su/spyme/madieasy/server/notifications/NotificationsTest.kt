package su.spyme.madieasy.server.notifications

import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.patch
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
import io.ktor.server.routing.patch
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
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class NotificationsTest {

    private val token = "123456:Z9_TEST_NONEXISTENT"
    private val now = Instant.parse("2026-10-12T10:00:00Z")

    // Вектора посчитаны отдельно от кода по описанию Telegram (Python, hmac+hashlib):
    // secret_key = HMAC_SHA256(key="WebAppData", msg=токен бота),
    // hash = hex(HMAC_SHA256(key=secret_key, msg=пары key=value без hash, по ключу, через «\n»)).
    // Время проверки — now (2026-10-12T10:00:00Z = 1791799200).
    private val userPart = "query_id=Z9_TEST&user=%7B%22id%22%3A42%2C%22first_name%22%3A%22__SMOKE__%22%7D"

    /** auth_date = now − 60 с, подписан токеном [token]. */
    private val valid = "auth_date=1791799140&$userPart&hash=d70dc98c4d2db2ebdc1db08e6688daae52f5a1a4638e79bf2569586956a18f8f"

    /** Та же строка, подписанная чужим токеном `999:Z9_OTHER`. */
    private val otherToken = "auth_date=1791799140&$userPart&hash=37ef58434e2c69b5daa25d9a72e96fc3670b4b59235c8b8e07cc0f90860c2937"

    /** Подпись верна, но auth_date = now − 2 суток. */
    private val stale = "auth_date=1791626400&$userPart&hash=9c9781a9192c49d4ba2432c2f7c49ce04088f4b0d7a4f07bf1a0a64134a708c9"

    /** Подпись верна, auth_date = now + 30 с: часы клиента чуть убежали вперёд. */
    private val slightlyAhead = "auth_date=1791799230&$userPart&hash=e5de3e7bc43aa7768fa874da87d2d3f8361031d02f1380bc78234e97de11bf50"

    /** Подпись верна, auth_date = now + 1 час. */
    private val farFuture = "auth_date=1791802800&$userPart&hash=4e973cb60c93f378d83e2d1dcd1b82a5634dd8bca877c6242eee3bc2fa0af030"

    @Test
    fun `подписанный initData даёт id пользователя`() {
        assertEquals(42L, InitData.verify(valid, token, now))
    }

    @Test
    fun `чужой токен, подмена и старая подпись не проходят`() {
        assertNull(InitData.verify(otherToken, token, now))
        assertNull(InitData.verify(valid.replace("%22id%22%3A42", "%22id%22%3A43"), token, now))
        assertNull(InitData.verify(stale, token, now))
        assertNull(InitData.verify("", token, now))
    }

    @Test
    fun `небольшое опережение часов клиента допустимо, дата из будущего — нет`() {
        assertEquals(42L, InitData.verify(slightlyAhead, token, now))
        assertNull(InitData.verify(farFuture, token, now))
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
        // Запись и удаление закрыты так же, как чтение.
        val put = client.put("/api/notifications/me") { contentType(ContentType.Application.Json); setBody("{}") }
        assertEquals(HttpStatusCode.Unauthorized, put.status)
        assertEquals(HttpStatusCode.Unauthorized, client.patch("/api/notifications/me") { contentType(ContentType.Application.Json); setBody("{}") }.status)
        assertEquals(HttpStatusCode.Unauthorized, client.delete("/api/notifications/me").status)
        assertEquals(HttpStatusCode.Unauthorized, client.put("/api/notifications/me") {
            header(INIT_DATA_HEADER, otherToken)
            contentType(ContentType.Application.Json)
            setBody("{}")
        }.status)
    }

    @Test
    fun `копия пересылает запрос на upstream вместе с initData`() = testApplication {
        externalServices {
            hosts("https://upstream.test") {
                routing {
                    get("/api/notifications/me") { call.respondText("""{"echo":"${call.request.headers[INIT_DATA_HEADER]}"}""") }
                    put("/api/notifications/me") { call.respondText(call.receiveText(), status = HttpStatusCode.Accepted) }
                    patch("/api/notifications/me") { call.respondText(call.receiveText(), status = HttpStatusCode.Accepted) }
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
        val patch = client.patch("/api/notifications/me") { contentType(ContentType.Application.Json); setBody("""{"x":2}""") }
        assertEquals("""{"x":2}""", patch.bodyAsText())
        assertEquals(HttpStatusCode.NoContent, client.delete("/api/notifications/me").status)
    }
}
