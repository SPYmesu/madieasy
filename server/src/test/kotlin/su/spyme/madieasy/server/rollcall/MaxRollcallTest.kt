package su.spyme.madieasy.server.rollcall

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.datetime.Clock
import kotlinx.datetime.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.toInstant
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import su.spyme.madieasy.data.model.CalendarSelection
import su.spyme.madieasy.data.model.DaySchedule
import su.spyme.madieasy.data.model.Frequency
import su.spyme.madieasy.data.model.Group
import su.spyme.madieasy.data.model.Lesson
import su.spyme.madieasy.data.model.LessonType
import su.spyme.madieasy.data.model.WeekSchedule
import su.spyme.madieasy.server.bot.GroupSchedules
import su.spyme.madieasy.server.bot.MAX_WEBHOOK_PATH
import su.spyme.madieasy.server.bot.MaxBot
import su.spyme.madieasy.server.bot.maxRoutes
import su.spyme.madieasy.server.cache.CacheService
import su.spyme.madieasy.server.notifications.INIT_DATA_HEADER
import su.spyme.madieasy.server.notifications.InitData
import su.spyme.madieasy.server.notifications.MAX_INIT_DATA_HEADER
import su.spyme.madieasy.server.offlineMadi
import su.spyme.madieasy.server.plugins.configureSerialization
import su.spyme.madieasy.server.seed
import su.spyme.madieasy.server.webapp.ZaochPages
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

private const val TOKEN = "Z9_TEST_NONEXISTENT"
private const val CHAT = -68000001L
private const val ELDER = 1L

/** Те же переклички через события и API мессенджера MAX. */
class MaxRollcallTest {

    private class Sent(val method: String, val params: Map<String, String>, val body: JsonObject, val mid: String) {
        val text get() = body["text"]?.jsonPrimitive?.content.orEmpty()
        val buttons: List<JsonObject> get() = body["attachments"]?.jsonArray?.single()?.jsonObject?.get("payload")?.jsonObject
            ?.get("buttons")?.jsonArray?.map { it.jsonArray.single().jsonObject }.orEmpty()
    }

    private val sent = CopyOnWriteArrayList<Sent>()
    private val admins: MutableSet<Long> = ConcurrentHashMap.newKeySet<Long>().apply { add(ELDER) }
    private val ids = AtomicInteger()
    /** Чем MAX отвечает вместо обычного: «метод путь» → код и сколько раз. */
    private val failures = ConcurrentHashMap<String, Triple<HttpStatusCode, AtomicInteger, String>>()

    private fun fail(call: String, status: HttpStatusCode, times: Int = Int.MAX_VALUE, body: String = """{"code":"z9","message":"z9"}""") {
        failures[call] = Triple(status, AtomicInteger(times), body)
    }

    private fun member(id: Long) = """{"user_id":$id,"first_name":"Имя$id","last_name":"Профиль","is_bot":false,"is_owner":false,"is_admin":${id in admins}}"""

    private val http = HttpClient(MockEngine { request ->
        val path = request.url.encodedPath
        val call = "${request.method.value} $path"
        val params = request.url.parameters.names().associateWith { request.url.parameters[it]!! }
        failures[call]?.takeIf { it.second.getAndDecrement() > 0 }?.let { return@MockEngine respond(it.third, it.first) }
        val json = when {
            path == "/me" -> """{"username":"z9_bot"}"""
            path == "/chats/$CHAT" -> """{"chat_id":$CHAT,"title":"Беседа"}"""
            path == "/chats/$CHAT/members/admins" -> """{"members":[${admins.joinToString { member(it) }},{"user_id":900,"is_bot":true}]}"""
            path == "/chats/$CHAT/members" -> """{"members":[${params["user_ids"]!!.split(',').joinToString { member(it.toLong()) }}]}"""
            else -> {
                val body = request.body.toByteArray().decodeToString().takeIf { it.isNotEmpty() }?.let { Json.parseToJsonElement(it).jsonObject } ?: JsonObject(emptyMap())
                val mid = "mid.z9-${ids.incrementAndGet()}"
                sent += Sent(call, params, body, mid)
                if (request.method == HttpMethod.Post && path == "/messages") """{"message":{"body":{"mid":"$mid","seq":1}}}""" else """{"success":true}"""
            }
        }
        respond(json)
    })
    private val bot = MaxBot(http, TOKEN, "https://max.invalid", SimpleMeterRegistry())
    private val chat = MaxChat(bot)

    private val monday = LocalDate(2026, 10, 12)
    private val now: Instant = LocalDateTime(monday, LocalTime(12, 30)).toInstant(MOSCOW)
    private val madi = offlineMadi(CacheService(SimpleMeterRegistry()).apply {
        seed("groups", listOf(Group(5, "2бАС1")))
        seed("groupCalendar:2бАС1", emptyList<CalendarSelection>())
        seed("schedule:5:2бАС1", WeekSchedule(listOf(DaySchedule("Понедельник", listOf(
            Lesson("12:20 - 13:50", "Физика", LessonType.LECTURE, Frequency.WEEKLY, "101", "Тестов Т.Т."),
        )))))
    })
    private val days = GroupSchedules(madi) { ZaochPages(emptyMap(), Instant.DISTANT_PAST) }
    private val scope = CoroutineScope(Dispatchers.Default)
    private val telegramStore = RollcallStore(postgres.getJdbcUrl("postgres", "postgres"), "postgres", "")
    private val store = telegramStore.on("max")
    private val service = RollcallService(store, chat, days, scope) { now }
    private val commands = BotCommands(service, chat, days)

    @BeforeTest
    fun setUp() {
        postgres.postgresDatabase.connection.use { it.createStatement().execute("TRUNCATE bot_users, bot_chats, bot_deletions, bot_sent CASCADE") }
    }

    @AfterTest
    fun tearDown() = scope.coroutineContext[Job]!!.cancel()

    private fun json(text: String) = Json.parseToJsonElement(text).jsonObject

    private suspend fun event(text: String) {
        val update = json(text)
        maxMessage(update)?.let { commands.message(it) } ?: commands.maxEvent(update, bot)
    }

    private suspend fun group(from: Long, text: String, replyTo: Long? = null) = event(
        """{"update_type":"message_created","message":{"sender":{"user_id":$from,"is_bot":false},"timestamp":${now.toEpochMilliseconds()},
            "recipient":{"chat_id":$CHAT,"chat_type":"chat"},
            ${replyTo?.let { """"link":{"type":"reply","sender":{"user_id":$it,"is_bot":false},"message":{"mid":"m"}},""" }.orEmpty()}
            "body":{"mid":"cmd-${ids.incrementAndGet()}","seq":1,"text":"$text"}}}""",
    )

    private suspend fun press(user: Long, data: String) = event(
        """{"update_type":"message_callback","callback":{"callback_id":"cb$user","payload":"$data","user":{"user_id":$user}},
            "message":{"recipient":{"chat_id":$CHAT,"chat_type":"chat"},"body":{"mid":"m","seq":1}}}""",
    )

    private suspend fun ready() {
        event("""{"update_type":"bot_started","chat_id":777,"user":{"user_id":$ELDER}}""")
        event("""{"update_type":"bot_admin_permissions_changed","chat_id":$CHAT,"is_channel":false,"is_admin":true}""")
        for (i in 1..2) group(ELDER, ".студент 01.12.2007 Фамилия$i Студент$i", replyTo = 10L + i)
        sent.clear()
    }

    private suspend fun until(what: String, condition: () -> Boolean) = withTimeout(10.seconds) { while (!condition()) delay(20) }
        .also { assertTrue(condition(), what) }

    @Test
    fun `перекличка от команды до итога`() = runBlocking {
        ready()
        assertEquals("Беседа" to listOf(ELDER), store.chat(CHAT)!!.let { it.title to it.admins.toList() })
        group(ELDER, "/setgroup 2бас1")
        sent.clear()
        group(ELDER, ".п")
        val r = assertNotNull(store.activeRollcall(CHAT, 0))
        until("не привязалась к паре") { store.rollcall(r.id)!!.lesson?.subject == "Физика" }

        val (result, tags, question) = sent.filter { it.method == "POST /messages" }
        // Итог идёт человеку, а не в чат: номер лички в MAX другой.
        assertEquals(mapOf("user_id" to "$ELDER"), result.params)
        // Упоминание срабатывает только с полным именем из профиля.
        assertTrue("<a href=\"max://user/11\">Имя11 Профиль</a>" in tags.text, tags.text)
        assertEquals(listOf("rc:${r.id}:HERE", "rc:${r.id}:REASON", "rc:${r.id}:ABSENT").toSet(), question.buttons.map { it["payload"]!!.jsonPrimitive.content }.toSet())
        assertEquals(listOf(question.mid, tags.mid, result.mid), store.rollcall(r.id)!!.let { listOf(it.messageId, it.tagMessageId, it.resultMessageId) })

        press(11, "rc:${r.id}:HERE")
        assertEquals("Спасибо, ответ передан старосте", sent.last { it.method == "POST /answers" }.body["notification"]!!.jsonPrimitive.content)
        until("счётчик не обновился") { sent.any { s -> s.method == "PUT /messages" && s.buttons.any { "(1)" in it["text"]!!.jsonPrimitive.content } } }
        val edited = sent.last { it.method == "PUT /messages" && it.buttons.isNotEmpty() }
        assertEquals(mapOf("message_id" to question.mid) to question.text, edited.params to edited.text)

        group(ELDER, ".пв")
        val deleted = sent.filter { it.method == "DELETE /messages" }.map { it.params["message_id"] }
        assertTrue(question.mid in deleted && tags.mid in deleted)
        assertTrue("На паре: 1</b>\nФамилия1 Студент1" in sent.last { it.method == "PUT /messages" }.text)
        // Telegram-беседы с тем же номером это не касается.
        assertNull(telegramStore.chat(CHAT))
        assertNull(telegramStore.rollcall(r.id))
    }

    @Test
    fun `команды слушаются только админа, а бот, которого убрали, беседу забывает`() = runBlocking {
        ready()
        group(11, ".п")
        assertNull(store.activeRollcall(CHAT, 0))
        assertTrue(sent.isEmpty())
        event("""{"update_type":"bot_removed","chat_id":$CHAT,"is_channel":false,"user":{"user_id":$ELDER}}""")
        assertNull(store.chat(CHAT))
        assertEquals(emptyList(), service.chatsOf(ELDER))
    }

    @Test
    fun `добавившему в беседу приходит подсказка про права, в каналах бот молчит`() = runBlocking {
        event("""{"update_type":"bot_added","chat_id":-5,"is_channel":true,"user":{"user_id":$ELDER}}""")
        assertTrue(sent.isEmpty())
        event("""{"update_type":"bot_added","chat_id":$CHAT,"is_channel":false,"user":{"user_id":$ELDER}}""")
        assertTrue("админом" in sent.single().text)
        assertEquals(mapOf("user_id" to "$ELDER"), sent.single().params)
    }

    @Test
    fun `MAX не отвечает – прав не лишаем, на «слишком часто» повторяем`() = runBlocking {
        ready()
        fail("GET /chats/$CHAT/members", HttpStatusCode.InternalServerError)
        assertNull(chat.isAdmin(CHAT, ELDER))
        fail("GET /chats/$CHAT/members", HttpStatusCode.Forbidden)
        assertEquals(false, chat.isAdmin(CHAT, ELDER))
        // 403 от защиты перед MAX – страница, а не ответ API.
        fail("GET /chats/$CHAT/members", HttpStatusCode.Forbidden, body = "<html>")
        assertNull(chat.isAdmin(CHAT, ELDER))
        failures.clear()
        fail("POST /messages", HttpStatusCode.TooManyRequests, times = 1)
        assertTrue(chat.send(CHAT, 0, "текст").messageId != null)
    }

    @Test
    fun `название беседы не загрузилось – узнаём его со следующей командой`() = runBlocking {
        fail("GET /chats/$CHAT", HttpStatusCode.InternalServerError, times = 1)
        ready()
        group(ELDER, ".все")
        assertEquals("Беседа", store.chat(CHAT)!!.title)
    }

    @Test
    fun `итог не дошёл старосте – перекличка не начинается`() = runBlocking {
        ready()
        fail("POST /messages", HttpStatusCode.Forbidden, times = 1)
        group(ELDER, ".п")
        assertTrue("Напишите боту в личку" in sent.last { it.method == "POST /messages" }.text)
        assertTrue(store.history(CHAT).isEmpty())
    }

    @Test
    fun `длинный список упоминаний уходит несколькими сообщениями и убирается целиком`() = runBlocking {
        ready()
        for (id in 100L..299L) store.saveStudent(CHAT, Student(id, "Фамилия$id Студент"))
        group(ELDER, ".п")
        val r = assertNotNull(store.activeRollcall(CHAT, 0))
        val tags = sent.filter { it.method == "POST /messages" && "max://user/" in it.text }
        assertTrue(tags.size > 1 && tags.all { it.text.length <= 3600 }, tags.map { it.text.length }.toString())
        assertEquals(202, tags.sumOf { it.text.split("max://user/").size - 1 })
        assertEquals(tags.map { it.mid }, r.tagMessageId!!.split(' '))
        group(ELDER, ".пв")
        val deleted = sent.filter { it.method == "DELETE /messages" }.map { it.params["message_id"] }
        assertTrue(deleted.containsAll(tags.map { it.mid }))
    }

    private fun signed(user: Long, token: String = TOKEN): String {
        val params = mapOf("auth_date" to Clock.System.now().epochSeconds.toString(), "user" to """{"id":$user}""")
        val check = params.toSortedMap().entries.joinToString("\n") { "${it.key}=${it.value}" }
        val hash = InitData.hmac(InitData.hmac("WebAppData".toByteArray(), token.toByteArray()), check.toByteArray()).joinToString("") { "%02x".format(it) }
        return params.entries.joinToString("&") { "${it.key}=${URLEncoder.encode(it.value, Charsets.UTF_8)}" } + "&hash=$hash"
    }

    @Test
    fun `приложение в MAX видит беседы MAX, подпись чужой соцсети не подходит`() = testApplication {
        val other = "123:Z9_TEST_NONEXISTENT"
        val telegram = RollcallService(telegramStore, chat, days, scope) { now }
        application {
            configureSerialization()
            routing { rollcallRoutes(listOf(RollcallBackend(INIT_DATA_HEADER, other, telegram), RollcallBackend(MAX_INIT_DATA_HEADER, TOKEN, service)), days, null, http) }
        }
        ready()
        suspend fun chats(name: String, value: String) = client.get("/api/rollcall/chats") { header(name, value) }
        val mine = chats(MAX_INIT_DATA_HEADER, signed(ELDER))
        assertEquals(listOf("$CHAT"), Json.parseToJsonElement(mine.bodyAsText()).jsonArray.map { it.jsonObject["id"]!!.jsonPrimitive.content })
        assertEquals("[]", chats(INIT_DATA_HEADER, signed(ELDER, other)).bodyAsText())
        assertEquals(HttpStatusCode.Unauthorized, chats(INIT_DATA_HEADER, signed(ELDER)).status)
        assertEquals(HttpStatusCode.Unauthorized, chats(MAX_INIT_DATA_HEADER, signed(ELDER, other)).status)
        assertEquals(HttpStatusCode.Unauthorized, client.get("/api/rollcall/chats").status)
    }

    @Test
    fun `вебхук ведёт беседы в переклички, а личку – в расписание`() = testApplication {
        application { routing { maxRoutes(bot, madi, SimpleMeterRegistry(), null, http, commands) } }
        ready()
        suspend fun post(chatId: Long, type: String, text: String) = client.post(MAX_WEBHOOK_PATH) {
            header("X-Max-Bot-Api-Secret", bot.webhookSecret)
            setBody("""{"update_type":"message_created","message":{"sender":{"user_id":$ELDER,"is_bot":false},"timestamp":${now.toEpochMilliseconds()},
                "recipient":{"chat_id":$chatId,"chat_type":"$type"},"body":{"mid":"m","seq":1,"text":"$text"}}}""")
        }
        post(CHAT, "chat", "2бАС1")
        post(777, "dialog", "2бАС1 12.10.2026")
        until("нет расписания") { sent.any { it.params["chat_id"] == "777" && "Физика" in it.text } }
        post(777, "dialog", "/settings")
        until("нет кнопки настроек") { sent.any { s -> s.buttons.any { it["payload"]?.jsonPrimitive?.content == "rollcall-$CHAT" } } }
        assertFalse(sent.any { it.params["chat_id"] == "$CHAT" }, "на обычные сообщения беседы бот молчит")
    }
}
