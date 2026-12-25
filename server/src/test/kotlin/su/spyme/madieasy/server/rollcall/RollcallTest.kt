package su.spyme.madieasy.server.rollcall

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.client.request.header
import io.ktor.client.request.post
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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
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
import su.spyme.madieasy.data.model.CalendarSelection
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
import su.spyme.madieasy.server.assistant.AssistantFixture
import su.spyme.madieasy.server.bot.AssistantChat
import su.spyme.madieasy.server.bot.botRoutes
import su.spyme.madieasy.server.testConfig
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
import kotlin.test.assertContains
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

private const val TOKEN = "123456:Z9_TEST_NONEXISTENT"
private const val CHAT = -100500L
private const val ELDER = 1L

/** Один Postgres со схемой на все тесты класса: запуск дороже самих тестов. */
internal val postgres by lazy {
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
    /** Методы, на которых Telegram сейчас отвечает 500. */
    private val broken: MutableSet<String> = ConcurrentHashMap.newKeySet()
    /** Выполняется, пока Telegram обрабатывает запрос: так ловим гонки. */
    @Volatile private var during: suspend (method: String, text: String) -> Unit = { _, _ -> }

    private val telegram = HttpClient(MockEngine { request ->
        val method = request.url.encodedPath.substringAfterLast('/')
        val body = Json.parseToJsonElement(request.body.toByteArray().decodeToString()).jsonObject
        val chat = body["chat_id"]?.jsonPrimitive?.long
        val id = messageIds.incrementAndGet()
        during(method, body["text"]?.jsonPrimitive?.content.orEmpty())
        val json = when {
            method in broken -> """{"ok":false,"error_code":500,"description":"Internal"}"""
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
    private val telegramBot = TelegramBot(telegram, TOKEN, "https://webapp.invalid", SimpleMeterRegistry())
    private val bot = TelegramChat(telegramBot)

    // Понедельник; пара «Физика» 12:20–13:50, «Химия» – в 16:00.
    private val monday = LocalDate(2026, 10, 12)
    private fun at(hour: Int, minute: Int, date: LocalDate = monday) = LocalDateTime(date, kotlinx.datetime.LocalTime(hour, minute)).toInstant(MOSCOW)
    @Volatile private var now: Instant = at(12, 30)
    private val physics = LessonRef(monday, "12:20 - 13:50", "Физика <1>")

    private val cache = CacheService(SimpleMeterRegistry()).apply {
        seed("groups", listOf(Group(5, "2бАС1"), Group(6, "2бАС2")))
        // График ответил, что для группы его нет: обычные учебные дни.
        seed("groupCalendar:2бАС1", emptyList<CalendarSelection>())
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

    private fun sql(statement: String) = postgres.postgresDatabase.connection.use { it.createStatement().execute(statement) }

    /** Новый экземпляр поверх той же базы – как после деплоя. */
    private fun restart() {
        service = RollcallService(store, bot, days, scope) { now }
        commands = BotCommands(service, bot, days)
    }

    private fun json(text: String) = Json.parseToJsonElement(text).jsonObject

    private suspend fun group(from: Long, text: String, replyTo: Long? = null, thread: Long? = null) = commands.telegramMessage(json(
        """{"message_id":${messageIds.incrementAndGet()},"date":${now.epochSeconds},"chat":{"id":$CHAT,"type":"supergroup","title":"Беседа"},"from":{"id":$from},
            ${thread?.let { """"is_topic_message":true,"message_thread_id":$it,""" }.orEmpty()}
            ${replyTo?.let { """"reply_to_message":{"from":{"id":$it,"is_bot":false}},""" }.orEmpty()}"text":"$text"}"""
    ))

    private suspend fun private(from: Long, text: String) =
        commands.telegramMessage(json("""{"message_id":1,"date":${now.epochSeconds},"chat":{"id":$from,"type":"private"},"from":{"id":$from},"text":"$text"}"""))

    private suspend fun ready(students: Int = 2) {
        private(ELDER, "/start")
        for (i in 1..students) group(ELDER, ".студент 01.12.2007 Фамилия$i Имя$i", replyTo = 10L + i)
        sent.clear()
    }

    private suspend fun until(what: String, condition: () -> Boolean) = withTimeout(10.seconds) {
        while (!condition()) delay(20)
    }.also { assertTrue(condition(), what) }

    private suspend fun lastText(chat: Long) = sent.last { it.method == "sendMessage" && it.long("chat_id") == chat }.text

    @Test
    fun `перекличка от команды до истории`() = runBlocking {
        ready()
        group(ELDER, "/setgroup 2бас1")
        group(ELDER, ".п")
        val r = assertNotNull(store.activeRollcall(CHAT, 0))
        // Идёт «Физика», и перекличка сама к ней привязывается, уже после запуска.
        until("не привязалась к паре") { store.rollcall(r.id)!!.lesson == physics }
        assertTrue(sent.any { it.method == "sendMessage" && it.long("chat_id") == ELDER }, "итог старосте не ушёл")

        commands.telegramCallback(json("""{"id":"q","from":{"id":11},"message":{"chat":{"id":$CHAT}},"data":"rc:${r.id}:HERE"}"""), telegramBot)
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
        val deleted = sent.filter { it.method == "deleteMessage" }.map { it.body["message_id"]!!.jsonPrimitive.content }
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
    fun `Telegram не ответил при завершении – итог и уборка повторяются, объявление одно`() = runBlocking {
        ready()
        group(ELDER, ".п")
        val r = store.activeRollcall(CHAT, 0)!!
        broken += listOf("deleteMessage", "editMessageText")
        assertTrue(service.finish(r))
        fun announced() = sent.count { it.text.startsWith("🙋 Перекличка завершена") }
        assertEquals(0, announced())
        broken.clear(); restart(); service.tick(); service.tick()
        assertEquals(1, announced())
        assertTrue(sent.any { it.method == "deleteMessage" && it.long("message_id").toString() == r.messageId })
        assertTrue("Перекличка завершена" in sent.last { it.method == "editMessageText" }.text)
    }

    @Test
    fun `завершили, пока перекличка запускалась, – кнопки не остаются в беседе`() = runBlocking {
        ready()
        during = { method, text ->
            if (method == "sendMessage" && text.startsWith(ChatSettings.DEFAULT_MESSAGE)) {
                during = { _, _ -> }
                service.finish(store.activeRollcall(CHAT, 0)!!)
            }
        }
        group(ELDER, ".п")
        val r = store.history(CHAT).single().rollcall
        val deleted = sent.filter { it.method == "deleteMessage" }.map { it.body["message_id"]!!.jsonPrimitive.content }
        assertTrue(r.messageId != null && r.messageId in deleted && r.tagMessageId in deleted)
        assertEquals(1, sent.count { it.text.startsWith("🙋 Перекличка завершена") })
    }

    @Test
    fun `id сообщений не сохранились – беседа остаётся чистой`() = runBlocking {
        ready()
        during = { method, text ->
            if (method == "sendMessage" && text.startsWith(ChatSettings.DEFAULT_MESSAGE)) {
                during = { _, _ -> }
                sql("ALTER TABLE rollcalls RENAME TO rollcalls_gone")
            }
        }
        try {
            runCatching { group(ELDER, ".п") }
        } finally { sql("ALTER TABLE rollcalls_gone RENAME TO rollcalls") }
        val shown = sent.filter { it.method == "sendMessage" }.map { it.messageId.toString() }
        assertEquals(3, shown.size)
        // Пока база молчит, карточка нужна: перекличка могла остаться.
        assertTrue(sent.none { it.method == "deleteMessage" })
        until("сообщения не убраны") { sent.count { it.method == "deleteMessage" } == 3 }
        assertNull(store.activeRollcall(CHAT, 0))
        assertEquals(shown.toSet(), sent.filter { it.method == "deleteMessage" }.map { it.body["message_id"]!!.jsonPrimitive.content }.toSet())
    }

    @Test
    fun `напоминание убирается, даже если Telegram ответил не сразу`() = runBlocking {
        ready()
        group(ELDER, ".п")
        group(ELDER, ".игнор")
        val reminder = sent.last { "Не забудьте" in it.text }.messageId
        broken += "deleteMessage"
        now += 2.minutes; service.tick()
        broken.clear(); service.tick()
        assertTrue(sent.any { it.method == "deleteMessage" && it.long("message_id") == reminder })
    }

    @Test
    fun `база недоступна – обычные сообщения в личке обрабатываются дальше`() = runBlocking {
        val dead = RollcallStore("jdbc:postgresql://127.0.0.1:1/none", "", "")
        // false – сообщение уйдёт прежнему обработчику, который и ответит на /start.
        assertFalse(BotCommands(RollcallService(dead, bot, days, scope) { now }, bot, days).telegramMessage(
            json("""{"message_id":1,"date":${now.epochSeconds},"chat":{"id":5,"type":"private"},"from":{"id":5},"text":"/start"}""")))
    }

    @Test
    fun `Telegram не отвечает – не лишаем старосту прав`() = api {
        restart()
        broken += listOf("getChatMember", "getChatAdministrators")
        assertEquals(HttpStatusCode.ServiceUnavailable, ask(HttpMethod.Get, "", signed(ELDER)).status)
        group(ELDER, ".п")
        assertNull(assertNotNull(store.activeRollcall(CHAT, 0)).resultMessageId)
        // Вдруг он уже не админ: имена и ответы в личку не уходят.
        assertFalse("Фамилия1" in lastText(ELDER), lastText(ELDER))
        group(11, ".пв")
        assertNotNull(store.activeRollcall(CHAT, 0))
        // Состав и чужую перекличку без подтверждённых прав не трогаем, свою завершить можно.
        group(ELDER, ".студент Новый Студент", replyTo = 77)
        assertTrue(store.students(CHAT).none { it.userId == 77L })
        group(ELDER, ".пв")
        assertNull(store.activeRollcall(CHAT, 0))
        store.createRollcall(CHAT, 0, 11, "?", null, now, null)
        group(ELDER, ".пв")
        assertNotNull(store.activeRollcall(CHAT, 0))
    }

    @Test
    fun `права отозвали посреди переклички – личный итог без имён`() = runBlocking {
        ready()
        group(ELDER, ".п")
        val r = store.activeRollcall(CHAT, 0)!!
        admins -= ELDER
        now += 6.minutes
        service.answer(r.id, CHAT, 11, Answer.HERE)
        fun edits() = sent.filter { it.method == "editMessageText" && it.long("chat_id") == ELDER }
        until("итог не обновился") { edits().any { "больше не админ" in it.text } }
        assertFalse("Фамилия1" in edits().last().text)
        // И при сбое проверки прав имена не возвращаются.
        sent.clear(); broken += "getChatMember"; now += 6.minutes
        service.answer(r.id, CHAT, 12, Answer.HERE)
        until("карточка не обновилась") { sent.any { it.method == "editMessageText" && it.long("chat_id") == CHAT } }
        delay(200)
        assertTrue(edits().isEmpty())
    }

    @Test
    fun `опоздавшая команда завершения не закрывает следующую перекличку`() = runBlocking {
        ready()
        group(ELDER, ".п")
        now -= 1.minutes
        group(ELDER, ".пв")
        assertNotNull(store.activeRollcall(CHAT, 0))
        now += 1.minutes
        group(ELDER, ".пв")
        assertNull(store.activeRollcall(CHAT, 0))
    }

    @Test
    fun `запуск сорвался вместе с Telegram – отправленное убирается позже`() = runBlocking {
        ready()
        during = { method, text -> if (method == "sendMessage" && text.startsWith(ChatSettings.DEFAULT_MESSAGE)) broken += listOf("sendMessage", "deleteMessage") }
        group(ELDER, ".п")
        assertTrue(store.history(CHAT).isEmpty())
        during = { _, _ -> }; broken.clear()
        val shown = sent.filter { it.method == "sendMessage" }.map { it.messageId.toString() }
        assertEquals(2, shown.size)
        service.tick()
        assertEquals(shown.toSet(), sent.filter { it.method == "deleteMessage" }.map { it.body["message_id"]!!.jsonPrimitive.content }.toSet())
    }

    @Test
    fun `ответ не сохранился – студент об этом узнаёт`() = runBlocking {
        val dead = RollcallService(RollcallStore("jdbc:postgresql://127.0.0.1:1/none", "", ""), bot, days, scope) { now }
        BotCommands(dead, bot, days).telegramCallback(json("""{"id":"q","from":{"id":11},"message":{"chat":{"id":$CHAT}},"data":"rc:1:HERE"}"""), telegramBot)
        assertTrue("нажмите ещё раз" in sent.single { it.method == "answerCallbackQuery" }.text)
    }

    @Test
    fun `дата рождения при добавлении не обязательна, прежняя не стирается`() = runBlocking {
        ready()
        group(ELDER, ".студент Новый Студент", replyTo = 20)
        group(ELDER, ".студент Другая Фамилия", replyTo = 11)
        group(ELDER, ".студент 45.12.2007 Битая Дата", replyTo = 21)
        assertEquals(
            listOf(Student(11, "Другая Фамилия", LocalDate(2007, 12, 1)), Student(12, "Фамилия2 Имя2", LocalDate(2007, 12, 1)), Student(20, "Новый Студент")),
            store.students(CHAT),
        )
    }

    @Test
    fun `итог большой группы умещается в сообщение и не теряет концовку`() {
        val r = Rollcall(1, CHAT, 0, "", null, now, null, now, null, null, ELDER, null)
        val text = resultText(r, (1L..100L).map { Entry(it, "Длиннофамильный$it Константин Константинович", if (it < 60) Answer.HERE else null, 0) })
        assertTrue(text.length <= 4000 && text.endsWith("✅ Перекличка завершена") && "не поместился" in text, "${text.length}")
        assertEquals(text.split("<b>").size, text.split("</b>").size)
    }

    @Test
    fun `правка удалённого студента его не возвращает`() = runBlocking {
        ready()
        store.deleteStudent(CHAT, 11)
        assertFalse(store.updateStudent(CHAT, 11) { it.copy(name = "Новое Имя") })
        assertEquals(listOf(12L), store.students(CHAT).map { it.userId })
    }

    @Test
    fun `зависшая правка не затирает итог`() = runBlocking {
        ready()
        group(ELDER, ".п")
        val r = store.activeRollcall(CHAT, 0)!!
        val hung = CompletableDeferred<Unit>()
        during = { method, text -> if (method == "editMessageText" && text.startsWith(ChatSettings.DEFAULT_MESSAGE)) { during = { _, _ -> }; hung.complete(Unit); delay(500) } }
        service.answer(r.id, CHAT, 11, Answer.HERE)
        hung.await()
        service.answer(r.id, CHAT, 12, Answer.HERE)
        service.finish(r)
        val last = sent.last { it.method == "editMessageText" }.text
        assertTrue("На паре: 2" in last && "Перекличка завершена" in last, last)
    }

    @Test
    fun `после простоя перекличка ждёт ответы, нажатые вовремя`() = runBlocking {
        ready()
        group(ELDER, ".п")
        val id = store.activeRollcall(CHAT, 0)!!.id
        now += 61.minutes; restart(); service.tick()
        assertEquals("Спасибо, ответ передан старосте", service.answer(id, CHAT, 11, Answer.HERE))
        now += 2.minutes; service.tick()
        assertNull(store.activeRollcall(CHAT, 0))
        assertEquals(1, store.history(CHAT).single().here)
    }

    @Test
    fun `тему для приложения команды в других темах не меняют`() = runBlocking {
        ready()
        group(ELDER, ".все", thread = 7)
        assertNull(store.chat(CHAT)!!.settings.threadId)
        group(ELDER, ".п", thread = 8)
        group(ELDER, ".все", thread = 7)
        group(ELDER, ".п", thread = 7)
        assertEquals(8, store.chat(CHAT)!!.settings.threadId)
    }

    @Test
    fun `неизвестно, не праздник ли, – утром молчим и пробуем снова`() = runBlocking {
        ready()
        group(ELDER, "/setgroup 2бАС1")
        group(ELDER, "/morning on")
        cache.invalidate("groupCalendar:2бАС1")
        now = at(7, 31); service.tickMorning()
        assertEquals(0, sent.count { it.method == "sendRichMessage" })
        cache.seed("groupCalendar:2бАС1", emptyList<CalendarSelection>())
        now = at(8, 0); service.tickMorning(); service.tickMorning()
        assertEquals(1, sent.count { it.method == "sendRichMessage" })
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
        now = at(7, 31); service.tick(); service.tickMorning(); restart(); service.tick(); service.tickMorning()
        assertEquals(1, sent.count { "С днём рождения" in it.text && "Именинник Иван" in it.text })
        assertEquals(1, sent.count { it.method == "sendRichMessage" })
        // Вторник без пар: молчим.
        now = at(7, 31, LocalDate(2026, 10, 13)); service.tickMorning()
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

        commands.telegramMembership(json("""{"chat":{"id":$CHAT,"type":"supergroup","title":"Беседа"},"new_chat_member":{"status":"left"}}"""), own = true)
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
        store.markSent(CHAT, "morning", LocalDate(2026, 10, 12))
        // Событие из прежней беседы потерялось, пришло второе – из новой.
        commands.telegramMessage(json("""{"chat":{"id":-777,"type":"supergroup"},"migrate_from_chat_id":$CHAT}"""))
        assertEquals(2, store.students(-777).size)
        assertNotNull(store.activeRollcall(-777, 0))
        assertFalse(store.markSent(-777, "morning", LocalDate(2026, 10, 12)))
        assertNull(store.chat(CHAT))
    }

    @Test
    fun `в новой супергруппе уже поработали – перенос ничего не теряет, повтор безвреден`() = runBlocking {
        ready()
        store.updateSettings(CHAT) { it.copy(group = GroupRef("2бАС1", 5), timer = 45) }
        group(ELDER, ".п")
        val old = store.activeRollcall(CHAT, 0)!!.id
        service.answer(old, CHAT, 11, Answer.HERE)
        // Команды по новому id обработаны раньше самого переезда.
        store.saveChat(-777, "Супергруппа", listOf(ELDER))
        store.updateSettings(-777) { it.copy(morning = true) }
        store.saveStudent(-777, Student(11, "Новое Имя"))
        store.saveStudent(-777, Student(30, "Третий Студент"))
        val fresh = store.createRollcall(-777, 0, ELDER, "текст", null, now, null)!!.id
        store.answer(fresh, -777, 30, Answer.HERE, now, 60)

        repeat(2) { store.migrateChat(CHAT, -777) }
        assertEquals(listOf(ELDER), store.chat(-777)!!.admins)
        // Запоздавшее событие по старому id заново завело пустую беседу: повтор переезда её просто вливает.
        store.saveChat(CHAT, "", listOf(ELDER))
        store.migrateChat(CHAT, -777)

        assertNull(store.chat(CHAT))
        with(store.chat(-777)!!) {
            assertEquals("Супергруппа", title)
            assertEquals(Triple(GroupRef("2бАС1", 5), 45, true), Triple(settings.group, settings.timer, settings.morning))
        }
        val born = LocalDate(2007, 12, 1)
        assertEquals(
            listOf(Student(11, "Новое Имя", born), Student(12, "Фамилия2 Имя2", born), Student(30, "Третий Студент")),
            store.students(-777),
        )
        assertEquals(mapOf(old to 1, fresh to 1), store.history(-777).associate { it.rollcall.id to it.here })
        assertEquals(fresh, store.activeRollcall(-777, 0)!!.id)
    }

    @Test
    fun `запуск отменён посреди отправки – беседа остаётся чистой`() = runBlocking {
        ready()
        val hung = CompletableDeferred<Unit>()
        during = { method, text ->
            if (method == "sendMessage" && text.startsWith(ChatSettings.DEFAULT_MESSAGE)) {
                during = { _, _ -> }
                hung.complete(Unit)
                awaitCancellation()
            }
        }
        val start = scope.launch { service.start(store.chat(CHAT)!!, 0, ELDER, null, null) }
        hung.await()
        // id уже отправленного лежат в базе, не дожидаясь конца запуска.
        with(store.activeRollcall(CHAT, 0)!!) { assertTrue(tagMessageId != null && resultMessageId != null && messageId == null) }
        start.cancelAndJoin()
        assertTrue(store.history(CHAT).isEmpty())
        val shown = sent.filter { it.method == "sendMessage" }.map { it.messageId.toString() }
        assertEquals(2, shown.size)
        assertEquals(shown.toSet(), sent.filter { it.method == "deleteMessage" }.map { it.body["message_id"]!!.jsonPrimitive.content }.toSet())
    }

    @Test
    fun `оборванный запуск убирается, а перекличка с ответами остаётся и завершается`() = runBlocking {
        ready()
        val empty = store.createRollcall(CHAT, 0, ELDER, "текст", null, now, null)!!.id
        store.setMessages(empty, null, "501 502", "503")
        val answered = store.createRollcall(CHAT, 7, ELDER, "текст", null, now, null)!!.id
        service.answer(answered, CHAT, 11, Answer.HERE)

        now += 6.minutes; service.tick()
        assertNull(store.rollcall(empty))
        assertEquals(listOf("501", "502", "503"), sent.filter { it.method == "deleteMessage" }.map { it.body["message_id"]!!.jsonPrimitive.content }.sorted())
        assertNotNull(store.activeRollcall(CHAT, 7))

        service.finish(store.rollcall(answered)!!)
        assertEquals(1, store.history(CHAT).single().here)
        assertEquals(1, sent.count { it.text.startsWith("🙋 Перекличка завершена") })

        // Процесс остановился сразу после удаления записи: сообщения уже в очереди.
        val stopped = store.createRollcall(CHAT, 9, ELDER, "текст", null, now, null)!!.id
        assertTrue(store.deleteUnanswered(stopped, listOf(ELDER to "601"), now))
        assertEquals(listOf(ELDER to "601"), store.dueDeletions(now))
    }

    @Test
    fun `запуск сорвался, но на вопрос уже ответили – ответ не пропадает`() = runBlocking {
        ready()
        during = { method, text ->
            if (method == "sendMessage" && text.startsWith(ChatSettings.DEFAULT_MESSAGE)) {
                service.answer(store.activeRollcall(CHAT, 0)!!.id, CHAT, 11, Answer.HERE)
                throw java.io.IOException("обрыв")
            }
        }
        group(ELDER, ".п")
        val r = assertNotNull(store.activeRollcall(CHAT, 0))
        assertEquals(Answer.HERE, store.entries(r.id).single { it.userId == 11L }.answer)
        assertTrue(sent.none { it.method == "deleteMessage" && it.body["message_id"]!!.jsonPrimitive.content == r.resultMessageId })
    }

    @Test
    fun `ответ на правку счётчиков потерялся – повторяем`() = runBlocking {
        ready()
        group(ELDER, ".п")
        val id = store.activeRollcall(CHAT, 0)!!.id
        val edits = AtomicLong()
        // Первый проход – карточка и итог: на обе правки ответа нет.
        during = { method, _ -> if (method == "editMessageText" && edits.incrementAndGet() <= 2) throw java.io.IOException("обрыв") }
        service.answer(id, CHAT, 11, Answer.HERE)
        until("правку не повторили") { sent.count { it.method == "editMessageText" } == 2 }
    }

    @Test
    fun `объявление и напоминание повторяются, только если точно не ушли`() = runBlocking {
        ready()
        group(ELDER, ".п")
        sent.clear()
        now += 30.minutes; broken += "sendMessage"; service.tick()
        broken.clear(); service.tick(); service.tick()
        assertEquals(1, sent.count { "Осталось минут" in it.text })

        fun announced() = sent.count { it.text.startsWith("🙋 Перекличка завершена") }
        broken += "sendMessage"
        service.finish(store.activeRollcall(CHAT, 0)!!)
        broken.clear(); service.tick(); service.tick()
        assertEquals(1, announced())

        // Ответ потерялся: объявление могло дойти, второй раз не шлём.
        group(ELDER, ".п")
        var attempts = 0
        during = { _, text -> if (text.startsWith("🙋 Перекличка завершена")) { attempts++; throw java.io.IOException("обрыв") } }
        service.finish(store.activeRollcall(CHAT, 0)!!)
        service.tick()
        assertEquals(1, attempts)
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
        application { configureSerialization(); routing { rollcallRoutes(listOf(RollcallBackend(INIT_DATA_HEADER, TOKEN, service)), days, null, telegram) } }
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
        commands.telegramMembership(json("""{"chat":{"id":$CHAT,"type":"supergroup","title":"Беседа"},"old_chat_member":{"status":"administrator"},"new_chat_member":{"status":"member"}}"""), own = false)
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
        // Кнопки правят по одной: чужую правку соседней не затираем.
        patch("", """{"buttons":{"HERE":"Тут"}}"""); patch("", """{"buttons":{"ABSENT":"Нет","REASON":""}}""")
        assertEquals(mapOf(Answer.HERE to "Тут", Answer.ABSENT to "Нет"), store.chat(CHAT)!!.settings.buttons)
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
        // Правка одного поля остальные не переписывает.
        patch("/students/11", """{"name":"Другое Имя"}"""); patch("/students/11", """{"position":2}""")
        assertEquals(Student(11, "Другое Имя", LocalDate(2007, 12, 1)), store.students(CHAT).last())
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

    @Test
    fun `написавший впервые по ссылке за ответом тоже запоминается`() = testApplication {
        val assistant = AssistantChat(AssistantFixture().assistant(), telegramBot, { null }, { null })
        application { routing { botRoutes(testConfig(botToken = TOKEN), telegramBot, offlineMadi(), SimpleMeterRegistry(), commands = commands, assistant = assistant) } }
        // Второй раз – после простоя: команды такое давнее молча пропускают.
        for ((user, age) in listOf(77L to 0, 78L to 3600)) {
            sent.clear()
            client.post("/bot/webhook") {
                header("X-Telegram-Bot-Api-Secret-Token", telegramBot.webhookSecret)
                setBody("""{"update_id":1,"message":{"message_id":1,"date":${now.epochSeconds - age},"chat":{"id":$user,"type":"private"},"from":{"id":$user},"text":"/start ask-0"}}""")
            }
            withTimeout(10.seconds) { while (sent.isEmpty()) delay(20) }
            assertContains(sent.single().text, "ещё раз")
            assertTrue(store.knowsUser(user))
        }
    }
}
