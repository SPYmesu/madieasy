package su.spyme.madieasy.server.bot

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.Instant
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import su.spyme.madieasy.data.model.DaySchedule
import su.spyme.madieasy.data.model.Frequency
import su.spyme.madieasy.data.model.Group
import su.spyme.madieasy.data.model.Lesson
import su.spyme.madieasy.data.model.LessonType
import su.spyme.madieasy.data.model.WeekSchedule
import su.spyme.madieasy.data.model.WeekType
import su.spyme.madieasy.data.model.ZaochLesson
import su.spyme.madieasy.server.cache.CacheService
import su.spyme.madieasy.server.offlineMadi
import su.spyme.madieasy.server.rollcall.maxMessage
import su.spyme.madieasy.server.seed
import su.spyme.madieasy.server.service.MadiService
import su.spyme.madieasy.server.service.weekTypeCacheKey
import su.spyme.madieasy.server.webapp.ZaochPages
import su.spyme.madieasy.server.webapp.zaochStartParam
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MaxBotTest {

    private val token = "Z9_TEST_NONEXISTENT"
    private val monday = LocalDate(2026, 9, 7)
    private val schedule = WeekSchedule(
        days = listOf(DaySchedule("Понедельник", listOf(
            Lesson("09:00-10:30", "Матанализ & <алгебра>", LessonType.LECTURE, Frequency.WEEKLY, "402", "Иванов И.И."),
            Lesson("10:40-12:10", "Физика", LessonType.LAB, Frequency.WEEKLY, "", ""),
        ))),
    )
    private val service = offlineMadi(CacheService(SimpleMeterRegistry()).apply {
        seed("groups", listOf(Group(1, "1бИТС3"), Group(2, "1бИТС3у"), Group(3, "2бА1")))
        seed("schedule:1:1бИТС3", schedule)
        seed("schedule:3:2бА1", schedule)
        seed(weekTypeCacheKey(), WeekType.NUMERATOR)
    })
    private val zaoch = {
        ZaochPages(mapOf("Z9заоч" to listOf(ZaochLesson(LocalDate(2026, 9, 20), "10:00", "Химия", "Петров", "101"))), Instant.DISTANT_PAST)
    }

    private fun answer(text: String) = runBlocking { coroutineScope { answerMax(text, service, zaoch, this, monday) } }

    @Test
    fun `точное имя важнее похожих, день открывается из даты запроса`() {
        val message = answer("1битс3 07.09")
        assertEquals("d20260907-group-1", message.startParam)
        assertEquals(
            """
            <b>📚 1бИТС3</b>
            Понедельник, 7 сентября · <i>числитель</i>

            <b>09:00-10:30</b> · 402
            <b>Матанализ &amp; &lt;алгебра&gt;</b>
            лек. · Иванов И.И.

            <b>10:40-12:10</b>
            <b>Физика</b>
            лаб.
            """.trimIndent(),
            message.html,
        )
    }

    @Test
    fun `без даты приходят сегодня и завтра`() {
        val message = answer("2бА1")
        assertEquals("group-3", message.startParam)
        assertTrue("7 сентября" in message.html && "8 сентября" in message.html, message.html)
        assertTrue(Regex("<(?!/?[bi]>)").find(message.html) == null, message.html)
    }

    @Test
    fun `несколько групп предлагаются кнопками, дата остаётся в запросе`() {
        val message = answer("итс 08.09")
        assertEquals(listOf("1бИТС3 08.09.2026", "1бИТС3у 08.09.2026"), message.choices)
        assertEquals(InlineQuery("1бИТС3", LocalDate(2026, 9, 8)), parseInlineQuery(message.choices.first(), monday))
    }

    @Test
    fun `точное имя находится и среди множества похожих, а список МАДИ не загрузился – так и говорим`() {
        val many = offlineMadi(CacheService(SimpleMeterRegistry()).apply {
            seed("groups", (1..30).map { Group(it, "1бИТС3к$it") } + Group(99, "1бИТС3"))
            seed("schedule:99:1бИТС3", schedule)
            seed(weekTypeCacheKey(), WeekType.NUMERATOR)
        })
        fun ask(text: String, from: MadiService) = runBlocking { coroutineScope { answerMax(text, from, zaoch, this, monday) } }
        assertEquals("d20260907-group-99", ask("1битс3 07.09", many).startParam)
        val cut = ask("итс3", many)
        assertTrue(cut.choices.size == 20 && "не все" in cut.html, cut.html)
        assertTrue("не загружается" in ask("1битс3", offlineMadi(CacheService(SimpleMeterRegistry()))).html)
    }

    @Test
    fun `заочная группа показывает ближайший день, неизвестная – подсказку`() {
        assertEquals("d20260920-" + zaochStartParam("Z9заоч"), answer("z9ЗАОЧ").startParam)
        assertTrue("Не нашёл" in answer("привет").html)
    }

    @Test
    fun `события разбираются, каналы и другие боты пропускаются`() {
        fun parse(json: String) = maxMessage(Json.parseToJsonElement(json).jsonObject)?.let { Triple(it.chatId, it.private, it.text) }
        fun message(text: String, type: String = "dialog", bot: Boolean = false) = parse(
            """{"update_type":"message_created","message":{"sender":{"user_id":5,"is_bot":$bot},
               "recipient":{"chat_id":42,"chat_type":"$type"},"body":{"mid":"m","text":"$text"}}}""",
        )
        assertEquals(Triple(42L, true, "/start"), parse("""{"update_type":"bot_started","chat_id":42,"user":{"user_id":5}}"""))
        assertEquals(Triple(42L, true, "1бИТС3"), message(" 1бИТС3 "))
        assertEquals(Triple(42L, false, ".п"), message(".п", type = "chat"))
        assertNull(message("1бИТС3", type = "channel"))
        assertNull(message("1бИТС3", bot = true))
        assertNull(parse("""{"update_type":"message_removed"}"""))
    }

    private class Sent(val path: String, val auth: String?, val chatId: String?, val body: String)

    private fun fakeMax(sent: MutableList<Sent>) = HttpClient(MockEngine { request ->
        sent += Sent(request.url.encodedPath, request.headers[HttpHeaders.Authorization], request.url.parameters["chat_id"], request.body.toByteArray().decodeToString())
        respond(if (request.url.encodedPath == "/me") """{"username":"z9_bot"}""" else """{"success":true}""")
    })

    @Test
    fun `подписка несёт секрет, сообщение – кнопку мини-приложения`() {
        val sent = CopyOnWriteArrayList<Sent>()
        val bot = MaxBot(fakeMax(sent), token, "https://max.invalid", SimpleMeterRegistry())
        runBlocking {
            assertTrue(bot.subscribe("https://webapp.invalid/bot/max"))
            assertTrue(bot.send(42, MaxMessage("Текст", "group-1", listOf("а", "б", "в"))))
        }
        assertTrue(sent.all { it.auth == token })
        assertEquals(bot.webhookSecret, Json.parseToJsonElement(sent.first().body).jsonObject["secret"]?.jsonPrimitive?.content)
        val message = sent.single { it.path == "/messages" }
        assertEquals("42", message.chatId)
        val rows = Json.parseToJsonElement(message.body).jsonObject["attachments"]!!.jsonArray.single()
            .jsonObject["payload"]!!.jsonObject["buttons"]!!.jsonArray
        assertEquals(listOf(2, 1, 1), rows.map { it.jsonArray.size })
        assertEquals(
            """{"type":"open_app","text":"Открыть расписание","web_app":"z9_bot","payload":"group-1"}""",
            rows.last().jsonArray.single().toString(),
        )
    }

    @Test
    fun `вебхук без верного секрета отвечает 403`() = testApplication {
        val http = fakeMax(CopyOnWriteArrayList())
        val bot = MaxBot(http, token, "https://max.invalid", SimpleMeterRegistry())
        application { routing { maxRoutes(bot, service, SimpleMeterRegistry(), null, http) } }
        suspend fun post(secret: String?) = client.post(MAX_WEBHOOK_PATH) {
            secret?.let { header("X-Max-Bot-Api-Secret", it) }
            setBody("""{"update_type":"bot_started","chat_id":42}""")
        }.status
        assertEquals(HttpStatusCode.Forbidden, post(null))
        assertEquals(HttpStatusCode.Forbidden, post("чужой"))
        assertEquals(HttpStatusCode.OK, post(bot.webhookSecret))
    }

    @Test
    fun `без токена событие пересылается дальше, а ответ возвращается как есть`() = testApplication {
        val forwarded = CopyOnWriteArrayList<Pair<String?, String>>()
        val upstream = HttpClient(MockEngine { request ->
            assertEquals("https://bot.invalid$MAX_WEBHOOK_PATH", request.url.toString())
            forwarded += request.headers["X-Max-Bot-Api-Secret"] to request.body.toByteArray().decodeToString()
            respond("", HttpStatusCode.Forbidden)
        })
        application { routing { maxRoutes(null, service, SimpleMeterRegistry(), "https://bot.invalid", upstream) } }
        val status = client.post(MAX_WEBHOOK_PATH) { header("X-Max-Bot-Api-Secret", "s"); setBody("{}") }.status
        assertEquals(HttpStatusCode.Forbidden, status)
        assertEquals(listOf<Pair<String?, String>>("s" to "{}"), forwarded.toList())
    }
}
