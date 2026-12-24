package su.spyme.madieasy.server.rollcall

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.client.request.header
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.http.headersOf
import io.ktor.server.routing.routing
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.datetime.Clock
import kotlinx.datetime.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.toInstant
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import su.spyme.madieasy.data.model.DaySchedule
import su.spyme.madieasy.data.model.Frequency
import su.spyme.madieasy.data.model.Group
import su.spyme.madieasy.data.model.Lesson
import su.spyme.madieasy.data.model.LessonType
import su.spyme.madieasy.data.model.WeekSchedule
import su.spyme.madieasy.data.network.MadiApi
import su.spyme.madieasy.server.bot.GroupSchedules
import su.spyme.madieasy.server.bot.TelegramBot
import su.spyme.madieasy.server.cache.CacheService
import su.spyme.madieasy.server.notifications.INIT_DATA_HEADER
import su.spyme.madieasy.server.notifications.InitData
import su.spyme.madieasy.server.offlineMadi
import su.spyme.madieasy.server.plugins.configureSerialization
import su.spyme.madieasy.server.seed
import su.spyme.madieasy.server.service.MadiService
import su.spyme.madieasy.server.webapp.ZaochPages
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

private const val TOKEN = "123456:Z9_TEST_NONEXISTENT"
private const val CHAT = -100500L
private const val ELDER = 1L

/** Один Postgres со схемой на все тесты класса: запуск дороже самих тестов. */
private val postgres by lazy {
    EmbeddedPostgres.builder().start().also { pg ->
        Runtime.getRuntime().addShutdownHook(Thread { pg.close() })
        RollcallStore(pg.getJdbcUrl("postgres", "postgres"), "postgres", "").migrate()
    }
}

class RollcallTest {

    private class Sent(val method: String, val body: JsonObject, val messageId: Long) {
        fun long(key: String) = body[key]?.jsonPrimitive?.long
        val text get() = body["text"]?.jsonPrimitive?.content.orEmpty()
    }

    private val sent = CopyOnWriteArrayList<Sent>()
    private val admins: MutableSet<Long> = ConcurrentHashMap.newKeySet<Long>().apply { add(ELDER) }
    /** Куда Telegram не даёт писать. */
    private val closed: MutableSet<Long> = ConcurrentHashMap.newKeySet()
    private val messageIds = AtomicLong(100)

    private val telegram = HttpClient(MockEngine { request ->
        val method = request.url.encodedPath.substringAfterLast('/')
        val body = Json.parseToJsonElement(request.body.toByteArray().decodeToString()).jsonObject
        val chat = body["chat_id"]?.jsonPrimitive?.long
        val id = messageIds.incrementAndGet()
        val json = when {
            method.startsWith("send") && chat in closed -> """{"ok":false,"error_code":403,"description":"Forbidden"}"""
            method == "getChatMember" ->
                """{"ok":true,"result":{"status":"${if (body["user_id"]!!.jsonPrimitive.long in admins) "administrator" else "member"}"}}"""
            method == "getChatAdministrators" -> """{"ok":true,"result":[${admins.joinToString { """{"user":{"id":$it}}""" }}]}"""
            else -> {
                sent += Sent(method, body, id)
                """{"ok":true,"result":{"message_id":$id}}"""
            }
        }
        respond(json, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
    })
    private val bot = TelegramBot(telegram, TOKEN, "https://webapp.invalid", SimpleMeterRegistry())

    // Понедельник; пара «Физика» 12:20–13:50, «Химия» – в 16:00.
    private val monday = LocalDate(2026, 10, 12)
    private fun at(hour: Int, minute: Int, date: LocalDate = monday) = LocalDateTime(date, kotlinx.datetime.LocalTime(hour, minute)).toInstant(MOSCOW)
    @Volatile private var now: Instant = at(12, 30)
    private val physics = LessonRef(monday, "12:20 - 13:50", "Физика <1>")

    private val cache = CacheService(SimpleMeterRegistry()).apply {
        seed("groups", listOf(Group(5, "2бАС1"), Group(6, "2бАС2")))
        fun lesson(time: String, name: String) = Lesson(time, name, LessonType.LECTURE, Frequency.WEEKLY, "101", "Тестов Т.Т.")
        seed("schedule:5:2бАС1", WeekSchedule(listOf(DaySchedule("Понедельник", listOf(lesson(physics.time, physics.subject), lesson("16:00 - 17:30", "Химия"))))))
    }
    private val days = GroupSchedules(offlineMadi(cache)) { ZaochPages(emptyMap(), Instant.DISTANT_PAST) }
    private val scope = CoroutineScope(Dispatchers.Default)
    private lateinit var store: RollcallStore
    private lateinit var service: RollcallService
    private lateinit var commands: BotCommands

    @BeforeTest
    fun setUp() {
        postgres.postgresDatabase.connection.use { it.createStatement().execute("TRUNCATE bot_users, bot_chats, bot_deletions, bot_sent CASCADE") }
        store = RollcallStore(postgres.getJdbcUrl("postgres", "postgres"), "postgres", "")
        restart()
    }

    @AfterTest
    fun tearDown() = scope.coroutineContext[kotlinx.coroutines.Job]!!.cancel()

    /** Новый экземпляр поверх той же базы – как после деплоя. */
    private fun restart() {
        service = RollcallService(store, bot, days, scope) { now }
        commands = BotCommands(service, bot, days)
    }

    private fun json(text: String) = Json.parseToJsonElement(text).jsonObject

    private suspend fun group(from: Long, text: String, replyTo: Long? = null, thread: Long? = null) = commands.message(json(
        """{"message_id":${messageIds.incrementAndGet()},"date":${now.epochSeconds},"chat":{"id":$CHAT,"type":"supergroup","title":"Беседа"},"from":{"id":$from},
            ${thread?.let { """"is_topic_message":true,"message_thread_id":$it,""" }.orEmpty()}
            ${replyTo?.let { """"reply_to_message":{"from":{"id":$it,"is_bot":false}},""" }.orEmpty()}"text":"$text"}"""
    ))

    private suspend fun private(from: Long, text: String) =
        commands.message(json("""{"message_id":1,"date":${now.epochSeconds},"chat":{"id":$from,"type":"private"},"from":{"id":$from},"text":"$text"}"""))

    private suspend fun ready(students: Int = 2) {
        private(ELDER, "/start")
        for (i in 1..students) group(ELDER, ".студент 01.12.2007 Фамилия$i Имя$i", replyTo = 10L + i)
        sent.clear()
    }

    private suspend fun lastText(chat: Long) = sent.last { it.method == "sendMessage" && it.long("chat_id") == chat }.text

    @Test
    fun `перекличка от команды до истории`() = runBlocking {
        ready()
        group(ELDER, "/setgroup 2бас1")
        group(ELDER, ".п")
        val r = assertNotNull(store.activeRollcall(CHAT, 0))
        // Идёт «Физика», и перекличка сама к ней привязалась.
        assertEquals(physics, r.lesson)
        assertTrue(sent.any { it.method == "sendMessage" && it.long("chat_id") == ELDER }, "итог старосте не ушёл")

        commands.callback(json("""{"id":"q","from":{"id":11},"message":{"chat":{"id":$CHAT}},"data":"rc:${r.id}:HERE"}"""))
        assertEquals("Вас нет в списке, обратитесь к старосте", service.answer(r.id, CHAT, 99, Answer.HERE))
        // Кнопка из другой беседы к этой перекличке не относится.
        assertEquals("Эта перекличка уже неактивна", service.answer(r.id, -1, 12, Answer.HERE))

        group(ELDER, ".пв")
        val summary = store.history(CHAT).single()
        assertEquals(1 to 2, summary.here to summary.total)
        assertNotNull(summary.rollcall.finishedAt)
        val result = sent.last { it.method == "editMessageText" }.text
        assertTrue("На паре: 1</b>\nФамилия1 Имя1" in result && "Не ответили: 1</b>\nФамилия2 Имя2" in result, result)
        assertTrue("Физика &lt;1&gt;" in result, result)
        val deleted = sent.filter { it.method == "deleteMessage" }.map { it.long("message_id") }
        assertTrue(r.messageId in deleted && r.tagMessageId in deleted)
    }

    @Test
    fun `МАДИ завис – перекличка всё равно начинается`() = runBlocking {
        val hanging = MadiService(MadiApi(HttpClient(MockEngine { awaitCancellation() })), CacheService(SimpleMeterRegistry()), SimpleMeterRegistry())
        ready()
        store.updateSettings(CHAT) { it.copy(group = GroupRef("2бАС1", 5)) }
        val slow = GroupSchedules(hanging) { ZaochPages(emptyMap(), Instant.DISTANT_PAST) }
        service = RollcallService(store, bot, slow, scope) { now }
        commands = BotCommands(service, bot, slow)
        withTimeout(10.seconds) { group(ELDER, ".п") }
        assertNull(assertNotNull(store.activeRollcall(CHAT, 0)).lesson)
    }

    @Test
    fun `команды переклички слушаются только админа`() = runBlocking {
        ready()
        for (text in listOf(".п", ".все", "/setgroup 2бАС1", ".студент 01.12.2007 Чужой Человек")) group(11, text, replyTo = 50)
        assertNull(store.activeRollcall(CHAT, 0))
        assertEquals(2, store.students(CHAT).size)
        assertTrue(sent.isEmpty(), sent.joinToString { it.text })
    }

    @Test
    fun `в теме одна активная перекличка, в соседней можно свою`() = runBlocking {
        ready()
        group(ELDER, ".п", thread = 7)
        group(ELDER, ".п", thread = 7)
        assertTrue("уже идёт перекличка" in lastText(CHAT))
        group(ELDER, ".п", thread = 8)
        assertEquals(setOf(7L, 8L), store.activeRollcalls().map { it.threadId }.toSet())
        assertEquals(setOf(7L, 8L), store.chat(CHAT)!!.settings.topics.keys)
    }

    @Test
    fun `одновременные ответы не теряются, а завершает перекличку один вызов`() = runBlocking {
        ready(students = 30)
        group(ELDER, ".п")
        val r = store.activeRollcall(CHAT, 0)!!
        (11L..40L).map { user -> async(Dispatchers.Default) { service.answer(r.id, CHAT, user, Answer.HERE) } }.awaitAll()
        assertEquals(30, store.history(CHAT).single().here)
        val finished = (1..8).map { async(Dispatchers.Default) { service.finish(r) } }.awaitAll()
        assertEquals(1, finished.count { it })
        assertEquals(1, sent.count { it.text.startsWith("🙋 Перекличка завершена") })
        assertEquals("Эта перекличка уже неактивна", service.answer(r.id, CHAT, 11, Answer.ABSENT))
    }

    @Test
    fun `сменить ответ можно раз в минуту`() = runBlocking {
        ready()
        group(ELDER, ".п")
        val id = store.activeRollcall(CHAT, 0)!!.id
        service.answer(id, CHAT, 11, Answer.HERE)
        now += 20.seconds
        assertEquals("Сменить ответ можно раз в минуту, подождите ещё 40 сек.", service.answer(id, CHAT, 11, Answer.ABSENT))
        now += 40.seconds
        assertEquals("Ответ изменён", service.answer(id, CHAT, 11, Answer.ABSENT))
        assertEquals(listOf(Answer.ABSENT, null), store.entries(id).map { it.answer })
    }

    @Test
    fun `напоминания, удаление и автозавершение переживают рестарт`() = runBlocking {
        ready()
        group(ELDER, ".п")
        sent.clear()
        suspend fun reminders() = sent.count { "Осталось минут" in it.text }

        now += 29.minutes; service.tick()
        assertEquals(0, reminders())
        now += 1.minutes; service.tick()
        assertEquals(1, reminders())
        restart(); service.tick()
        assertEquals(1, reminders(), "после рестарта напомнили второй раз")

        val reminder = sent.last { "Осталось минут" in it.text }.messageId
        now += 2.minutes; service.tick()
        assertTrue(sent.any { it.method == "deleteMessage" && it.long("message_id") == reminder })

        // Простой до последних минут: приходит только ближайшее напоминание, а не все пропущенные.
        now += 24.minutes; service.tick(); service.tick()
        assertEquals(2, reminders())
        assertTrue("Осталось минут: 5" in lastText(CHAT))
        now += 4.minutes; service.tick()
        assertNull(store.activeRollcall(CHAT, 0))
    }

    @Test
    fun `не удалось написать старосте – перекличка не остаётся висеть`() = runBlocking {
        ready()
        closed += ELDER
        group(ELDER, ".п")
        assertTrue("Напишите боту в личку" in lastText(CHAT))
        assertTrue(store.history(CHAT).isEmpty())
        closed.clear(); closed += CHAT
        group(ELDER, ".п")
        assertTrue(store.history(CHAT).isEmpty())
        // Итог, уже ушедший в личку, убран.
        assertTrue(sent.any { it.method == "deleteMessage" && it.long("chat_id") == ELDER })
    }

    @Test
    fun `утреннее расписание и дни рождения приходят один раз`() = runBlocking {
        ready()
        group(ELDER, ".студент 12.10.2007 Именинник Иван", replyTo = 11)
        group(ELDER, "/setgroup 2бАС1")
        group(ELDER, "/morning on")
        sent.clear()
        now = at(7, 0); service.tick(); service.tick()
        now = at(7, 31); service.tick(); restart(); service.tick()
        assertEquals(1, sent.count { "С днём рождения" in it.text && "Именинник Иван" in it.text })
        assertEquals(1, sent.count { it.method == "sendRichMessage" })
        // Вторник без пар: молчим.
        now = at(7, 31, LocalDate(2026, 10, 13)); service.tick()
        assertEquals(1, sent.count { it.method == "sendRichMessage" })
    }

    @Test
    fun `история хранится до 1 августа, данные покинутой беседы – 30 дней`() = runBlocking {
        ready()
        group(ELDER, ".п")
        service.finish(store.activeRollcall(CHAT, 0)!!)
        now = at(12, 0, LocalDate(2027, 7, 31)); service.tick()
        assertEquals(1, store.history(CHAT).size)
        now = at(12, 0, LocalDate(2027, 8, 1)); service.tick()
        assertEquals(0, store.history(CHAT).size)
        assertEquals(2, store.students(CHAT).size)

        commands.membership(json("""{"chat":{"id":$CHAT,"type":"supergroup","title":"Беседа"},"new_chat_member":{"status":"left"}}"""), own = true)
        assertNull(store.chat(CHAT))
        now += 29.days; now = at(12, 0, LocalDate(2027, 8, 30)); service.tick()
        assertEquals(2, store.students(CHAT).size)
        now = at(12, 0, LocalDate(2027, 9, 1)); service.tick()
        assertEquals(0, store.students(CHAT).size)
    }

    @Test
    fun `беседа, ставшая супергруппой, сохраняет студентов и историю`() = runBlocking {
        ready()
        group(ELDER, ".п")
        commands.message(json("""{"chat":{"id":$CHAT,"type":"group"},"migrate_to_chat_id":-777}"""))
        assertEquals(2, store.students(-777).size)
        assertNotNull(store.activeRollcall(-777, 0))
        assertNull(store.chat(CHAT))
    }

    // ---- API webapp ----

    private fun signed(user: Long): String {
        val params = mapOf("auth_date" to Clock.System.now().epochSeconds.toString(), "user" to """{"id":$user}""")
        val check = params.toSortedMap().entries.joinToString("\n") { "${it.key}=${it.value}" }
        val hash = InitData.hmac(InitData.hmac("WebAppData".toByteArray(), TOKEN.toByteArray()), check.toByteArray()).joinToString("") { "%02x".format(it) }
        return params.entries.joinToString("&") { "${it.key}=${URLEncoder.encode(it.value, Charsets.UTF_8)}" } + "&hash=$hash"
    }

    private suspend fun ApplicationTestBuilder.ask(method: HttpMethod, path: String, initData: String?, body: String? = null) =
        client.request("/api/rollcall/chats$path") {
            this.method = method
            initData?.let { header(INIT_DATA_HEADER, it) }
            body?.let { contentType(ContentType.Application.Json); setBody(it) }
        }

    private fun api(block: suspend ApplicationTestBuilder.() -> Unit) = testApplication {
        application { configureSerialization(); routing { rollcallRoutes(service, days, TOKEN, null, telegram) } }
        ready()
        block()
    }

    @Test
    fun `данные беседы видит только действующий админ, писавший боту`() = api {
        group(ELDER, ".п")
        val id = store.activeRollcall(CHAT, 0)!!.id
        val paths = listOf("/$CHAT/students", "/$CHAT/rollcalls", "/$CHAT/rollcalls/$id")
        suspend fun statuses(initData: String?) = paths.map { ask(HttpMethod.Get, it, initData).status }.toSet()

        assertEquals(setOf(HttpStatusCode.OK), statuses(signed(ELDER)))
        assertEquals(setOf(HttpStatusCode.Unauthorized), statuses(null))
        assertEquals(setOf(HttpStatusCode.Unauthorized), statuses(signed(ELDER).replace("%22id%22%3A1", "%22id%22%3A2")))
        // Студент беседы писал боту, но не админ.
        private(11, "/start")
        assertEquals(setOf(HttpStatusCode.Forbidden), statuses(signed(11)))
        assertEquals("[]", ask(HttpMethod.Get, "", signed(11)).bodyAsText())
        // Админ, ни разу не писавший боту.
        admins += 2
        assertEquals(setOf(HttpStatusCode.Forbidden), statuses(signed(2)))

        // Старосту сняли: Telegram сообщил об этом боту.
        admins -= ELDER
        commands.membership(json("""{"chat":{"id":$CHAT,"type":"supergroup","title":"Беседа"},"old_chat_member":{"status":"administrator"},"new_chat_member":{"status":"member"}}"""), own = false)
        assertEquals(setOf(HttpStatusCode.Forbidden), statuses(signed(ELDER)))
        assertEquals("[]", ask(HttpMethod.Get, "", signed(ELDER)).bodyAsText())
    }

    @Test
    fun `чужая перекличка не открывается через свою беседу`() = api {
        group(ELDER, ".п")
        val id = store.activeRollcall(CHAT, 0)!!.id
        store.saveChat(-2, "Своя", listOf(ELDER))
        assertEquals(HttpStatusCode.NotFound, ask(HttpMethod.Get, "/-2/rollcalls/$id", signed(ELDER)).status)
        assertEquals(HttpStatusCode.NotFound, ask(HttpMethod.Post, "/-2/rollcalls/$id/finish", signed(ELDER)).status)
        assertNotNull(store.activeRollcall(CHAT, 0))
    }

    @Test
    fun `перекличка по паре из приложения`() = api {
        suspend fun start(date: String, time: String) =
            ask(HttpMethod.Post, "/$CHAT/rollcalls", signed(ELDER), """{"date":"$date","time":"$time","subject":"Физика"}""")
        suspend fun question() = sent.last { it.method == "sendMessage" && it.body["reply_markup"] != null }.text.substringBefore("\n")

        val ahead = start("2026-10-12", "16:00 - 17:30")
        assertEquals(HttpStatusCode.UnprocessableEntity, ahead.status)
        assertTrue("lesson_ahead" in ahead.bodyAsText())

        assertEquals(HttpStatusCode.OK, start("2026-10-12", "12:20 - 13:50").status)
        assertEquals(ChatSettings.DEFAULT_MESSAGE, question())
        assertTrue("already_active" in start("2026-10-09", "12:20 - 13:50").bodyAsText())

        service.finish(store.activeRollcall(CHAT, 0)!!)
        assertEquals(HttpStatusCode.OK, start("2026-10-09", "12:20 - 13:50").status)
        assertEquals("🙋 Кто был на паре «Физика» в пятницу с 12:20 по 13:50?", question())

        val history = Json.parseToJsonElement(ask(HttpMethod.Get, "/$CHAT/rollcalls", signed(ELDER)).bodyAsText()).jsonArray
        assertEquals(listOf("2026-10-09", "2026-10-12"), history.map { it.jsonObject["lesson"]!!.jsonObject["date"]!!.jsonPrimitive.content })
    }

    @Test
    fun `настройки и студенты меняются по частям и проверяются`() = api {
        suspend fun patch(path: String, body: String) = ask(HttpMethod.Patch, "/$CHAT$path", signed(ELDER), body)
        assertEquals(HttpStatusCode.OK, patch("", """{"group":"2бас1","timer":0,"morning":true}""").status)
        patch("", """{"birthdays":false}""")
        with(store.chat(CHAT)!!.settings) {
            assertEquals(GroupRef("2бАС1", 5), group)
            assertEquals(listOf(0, true, false), listOf(timer, morning, birthdays))
        }
        for (bad in listOf("""{"timer":5}""", """{"message":" "}""", """{"group":"нет такой"}""", """{"group":"2бАС"}""")) {
            assertEquals(HttpStatusCode.UnprocessableEntity, patch("", bad).status, bad)
        }
        assertEquals(HttpStatusCode.OK, patch("/students/12", """{"name":"Новая Фамилия","birthdate":"","position":1}""").status)
        assertEquals(listOf(Student(12, "Новая Фамилия"), Student(11, "Фамилия1 Имя1", LocalDate(2007, 12, 1))), store.students(CHAT))
        assertEquals(HttpStatusCode.UnprocessableEntity, patch("/students/12", """{"birthdate":"31.02.2007"}""").status)
        ask(HttpMethod.Delete, "/$CHAT/students/12", signed(ELDER))
        assertEquals(listOf(11L), store.students(CHAT).map { it.userId })
    }

    // ---- Разбор ----

    @Test
    fun `разбор команд, дат и имён`() {
        assertEquals(Command("п", "Кто тут?"), parseCommand(".П Кто тут?", "madieasy_bot"))
        assertEquals(Command("setgroup", "2бАС1"), parseCommand("/setgroup@MadiEasy_bot 2бАС1", "madieasy_bot"))
        for (other in listOf("/help@other_bot", "...", "привет", "/", ".5 балла")) assertNull(parseCommand(other, "madieasy_bot"), other)
        assertNull(parseBirthdate("31.02.2007", monday))
        assertNull(parseBirthdate("12.10.2027", monday))
        assertEquals("Иванов Иван", validName("  Иванов   Иван "))
        assertNull(validName("Иванов"))
        assertFalse(LessonRef(monday, "16:00", "Экзамен").isPast(at(17, 0)))
        assertTrue(LessonRef(monday, "9:00", "Экзамен").isPast(at(11, 0)))
        assertEquals("🙋 Кто был на паре «Физика» во вторник, 29 сентября, с 9:00 по 10:30?",
            pastQuestion(LessonRef(LocalDate(2026, 9, 29), "9:00 - 10:30", "Физика"), monday))
    }
}
