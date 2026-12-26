package su.spyme.madieasy.server.bot

import su.spyme.madieasy.server.captureLog
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import su.spyme.madieasy.server.assistant.AssistantFixture
import su.spyme.madieasy.server.offlineMadi
import su.spyme.madieasy.server.rollcall.GroupRef
import su.spyme.madieasy.server.testConfig
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

private const val TOKEN = "123456:Z9_TEST_NONEXISTENT"
private const val CHAT = -100500L

/** Чья группа не читается: база лежит. */
private const val BROKEN = 4L

/** Из другой группы. */
private const val OTHER = 5L

/** Помощник через настоящий вебхук: кому отвечает, кого помнит и что молчит. */
class AssistantChatTest : AssistantFixture() {

    private val sent = Channel<Pair<String, JsonObject>>(Channel.UNLIMITED)
    private var messages = 0
    private val failures = ArrayDeque<Pair<HttpStatusCode, String>>()
    private val telegram = HttpClient(MockEngine { r ->
        val method = r.url.encodedPath.substringAfterLast('/')
        val failure = if (method == "editMessageText") failures.removeFirstOrNull() else null
        if (method != "getMe") sent.send(method to Json.parseToJsonElement(r.body.toByteArray().decodeToString()).jsonObject)
        failure?.let { (code, text) -> return@MockEngine respond(if (text.isEmpty()) "" else """{"ok":false,"error_code":${code.value},"description":"$text"}""", code) }
        respond("""{"ok":true,"result":{"username":"madi_test_bot","message_id":${if (method == "getMe") 0 else ++messages}}}""", HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
    })
    private val bot = TelegramBot(telegram, TOKEN, "https://webapp.invalid", registry).also { runBlocking { it.resolveUsername() } }

    private var mine: GroupRef? = own
    private var onGroupRead = {}

    /** Группа есть у человека 1 и у беседы, у человека 2 своей нет. */
    private val chat = AssistantChat(assistant(), bot, { onGroupRead(); if (it == BROKEN) error("база недоступна") else if (it == 1L) mine else if (it == OTHER) GroupRef("2бАС2", 2) else null }, { own }, 500.milliseconds) { now }

    private fun test(block: suspend (say: suspend (String) -> Unit) -> Unit) = testApplication {
        application { routing { botRoutes(testConfig(botToken = TOKEN), bot, offlineMadi(), registry, assistant = chat) } }
        block { update -> client.post("/bot/webhook") { header("X-Telegram-Bot-Api-Secret-Token", bot.webhookSecret); setBody(update) } }
    }

    private suspend fun next() = withTimeout(10.seconds) { sent.receive() }
    private suspend fun silence() = assertNull(withTimeoutOrNull(300.milliseconds) { sent.receive() })

    private fun message(text: String, user: Long = 1, chatId: Long = user, extra: String = "") =
        """{"update_id":1,"message":{"message_id":9,"date":${now.epochSeconds},"from":{"id":$user},"chat":{"id":$chatId,"type":"${if (chatId > 0) "private" else "supergroup"}"},"text":"$text"$extra}}"""

    private val Pair<String, JsonObject>.text get() = (second["text"] ?: second["rich_message"]!!.jsonObject["html"])!!.jsonPrimitive.content

    @Test
    fun `в личке отвечает на вопрос, а приветствие остаётся прежним`() = test { say ->
        say(message("что завтра"))
        next().let { assertEquals("sendRichMessage", it.first); assertContains(it.text, "115л") }
        say(message("а кто ведёт?"))
        assertContains(next().text, "Зая П.П.")
        say(message("/start"))
        assertContains(next().text, "Привет!")
        say(message("что завтра", user = 2))
        assertContains(next().text, "/setgroup")
        say(message("что завтра", extra = ""","via_bot":{"id":5}"""))
        silence()
    }

    @Test
    fun `база недоступна – просит назвать группу, а inline предлагает спросить`() = test { say ->
        say(message("что завтра", user = BROKEN))
        assertContains(next().text, "Назовите её в вопросе")
        say(message("расписание 2бас1 на завтра", user = BROKEN))
        assertContains(next().text, "115л")
        say(inline("зав", user = BROKEN))
        next().let { assertEquals("answerInlineQuery", it.first); assertContains(it.second["results"].toString(), "Задать вопрос") }
    }

    @Test
    fun `в беседе отвечает на упоминание, и разговор у каждого свой`() = test { say ->
        say(message("что завтра", chatId = CHAT))
        say(message("@madi_test_bot2 что завтра", chatId = CHAT))
        silence()
        say(message("@madi_test_bot что завтра?", chatId = CHAT, extra = ""","is_topic_message":true,"message_thread_id":77"""))
        next().second.let {
            assertEquals("77", it["message_thread_id"]!!.jsonPrimitive.content)
            assertEquals("9", it["reply_parameters"]!!.jsonObject["message_id"]!!.jsonPrimitive.content)
        }
        say(message("@madi_test_bot некст", user = 2, chatId = CHAT))
        assertContains(next().text, "Математический анализ")

        // Первый листает дни, второй – пары; ответ боту продолжает разговор и без упоминания.
        val reply = ""","reply_to_message":{"message_id":3,"from":{"id":7,"username":"madi_test_bot"}}"""
        say(message("а после?", chatId = CHAT, extra = reply))
        assertContains(next().text, "14 октября")
        say(message("а потом?", user = 2, chatId = CHAT, extra = reply))
        assertContains(next().text, "Потом, завтра")
        // Команда ответом на сообщение бота – всё равно команда.
        say(message(".перекличкавсё", chatId = CHAT, extra = reply))
        silence()
        // Кто с помощником не говорил, отвечает не ему – например, на перекличку.
        say(message("я опоздаю", user = 3, chatId = CHAT, extra = reply))
        silence()
    }

    @Test
    fun `кнопка варианта – тот же вопрос`() = test { say ->
        say(message("расписание 2бас"))
        val button = next().second["reply_markup"]!!.jsonObject["inline_keyboard"]!!.jsonArray[0].jsonArray[0].jsonObject
        // Второе сообщение с вариантами не отбирает вопрос у кнопок первого.
        say(message("как получить справку"))
        next()
        val log = captureLog("AssistantQuestions") {
            say("""{"update_id":2,"callback_query":{"id":"q","from":{"id":1},"data":"${button["callback_data"]!!.jsonPrimitive.content}","message":{"message_id":1,"chat":{"id":1,"type":"private"}}}}""")
            assertEquals("answerCallbackQuery", next().first)
            assertContains(next().text, "2бАС1")
        }
        assertEquals("расписание 2бас", log.single()["choiceOf"]!!.jsonPrimitive.content)
    }

    @Test
    fun `длинный ответ режется без незакрытых тегов`() {
        assertEquals("<b>Вопрос</b>\n…", AssistantChat.fit("<b>Вопрос\n" + "а".repeat(4000) + "</b>"))
    }

    private fun inline(q: String, user: Long = 1) = """{"update_id":3,"inline_query":{"id":"i","from":{"id":$user},"query":"$q"}}"""

    @Test
    fun `inline – своя группа только для себя, поиск группы прежний`() = test { say ->
        say(inline("зав"))
        next().second.let {
            assertEquals("true", it["is_personal"]!!.jsonPrimitive.content)
            assertContains(it["results"].toString(), "115л")
        }
        say(inline("зав", user = 2))
        next().second.let {
            assertEquals(0, it["results"]!!.jsonArray.size)
            assertContains(it["button"].toString(), "setgroup")
        }
        for (q in listOf("2бас9", "реклама", "ка")) {
            say(inline(q))
            assertNull(next().second["is_personal"], q)
        }
    }

    private fun chosen(card: String, q: String, user: Long = 1, message: String = "m1") =
        """{"update_id":4,"chosen_inline_result":{"result_id":"$card","from":{"id":$user},"query":"$q","inline_message_id":"$message"}}"""

    /** Код карточки «Задать вопрос», которую человек 1 увидел в строке ввода. */
    private fun card(q: String) = chat.askCard(q, 1, mine)["id"]!!.jsonPrimitive.content

    /** Переход по ссылке мимо вебхука: тот отвечает раньше, чем запомнятся варианты. Возвращает id ответа. */
    private suspend fun open(card: String, user: Long): Int {
        chat.start(Json.parseToJsonElement(message("/start $card", user)).jsonObject["message"]!!.jsonObject)
        next()
        return messages
    }

    private fun pressed(data: String, user: Long = 1, message: String = "m1") =
        """{"update_id":5,"callback_query":{"id":"q","from":{"id":$user},"data":"$data","inline_message_id":"$message"}}"""

    @Test
    fun `inline – готовый ответ виден сразу, а в статистику идёт только отправленный вопрос`() = test { say ->
        val log = captureLog("AssistantQuestions") {
            say(inline("во сколько завтра пары"))
            val card = next().second["results"]!!.jsonArray.single().jsonObject
            assertEquals("assistant", card["id"]!!.jsonPrimitive.content)
            assertContains(card["input_message_content"].toString(), "❓ <b>во сколько завтра пары</b>")
            say(chosen("assistant", "во сколько завтра пары"))
            // Ответ уже в сообщении, дописывать нечего.
            silence()
        }.single()
        assertEquals("inline", log["source"]!!.jsonPrimitive.content)
        assertEquals("answered", log["outcome"]!!.jsonPrimitive.content)
        val asker = log["asker"]!!.jsonPrimitive.content
        assertEquals(bot.askerCode(1), asker)
        assertNotEquals(bot.askerCode(2), asker)
    }

    @Test
    fun `inline – при сбое Telegram ответ досылается, а непринятый заменяется объяснением`() = test { say ->
        val busy = HttpStatusCode.TooManyRequests to "Too Many Requests"
        val markup = HttpStatusCode.BadRequest to "Bad Request: can't parse entities"
        failures += busy
        say(chosen(card("что завтра"), "что завтра", message = "f1"))
        assertEquals(next().text, next().text)

        for ((i, codes) in listOf(listOf(markup), listOf(busy, markup), listOf(busy, busy)).withIndex()) {
            failures += codes
            say(chosen(card("что завтра"), "что завтра", message = "f${i + 2}"))
            repeat(codes.size) { next() }
            assertContains(next().text, "Не получилось ответить")
        }

        // Ответ на первую правку потерялся: она могла и дойти, объяснение сбоя её затёрло бы.
        failures += listOf(HttpStatusCode.GatewayTimeout to "", busy)
        say(chosen(card("что завтра"), "что завтра", message = "f6"))
        repeat(2) { assertContains(next().text, "115л") }
        silence()

        // Ответ уже в сообщении.
        failures += HttpStatusCode.BadRequest to "Bad Request: message is not modified"
        say(chosen(card("что завтра"), "что завтра", message = "f5"))
        assertContains(next().text, "115л")
        silence()
    }

    @Test
    fun `inline – запоздалый повтор не затирает ответ на выбранный вариант, а вопрос считается один раз`() = test { say ->
        val log = captureLog("AssistantQuestions") {
            failures += HttpStatusCode.TooManyRequests to "Too Many Requests"
            val card = card("расписание 2бас")
            say(chosen(card, "расписание 2бас"))
            val first = next()
            val option = first.second["reply_markup"]!!.jsonObject["inline_keyboard"]!!.jsonArray[0].jsonArray[0].jsonObject["callback_data"]!!.jsonPrimitive.content
            // Нажали дважды, пока первая правка повторялась.
            repeat(2) { say(pressed(option)) }
            val answers = List(4) { next() }
            assertEquals(2, answers.count { it.first == "answerCallbackQuery" })
            val edits = answers.filter { it.first == "editMessageText" }
            assertEquals(first.text, edits.first().text)
            assertContains(edits.last().text, "2бАС1")
            // Событие об отправке пришло ещё раз: ответ уже есть.
            say(chosen(card, "расписание 2бас"))
            assertNull(withTimeoutOrNull(1.seconds) { sent.receive() })
        }
        assertEquals(listOf(null, "расписание 2бас"), log.map { it["choiceOf"]?.jsonPrimitive?.content })
    }

    @Test
    fun `inline – правка не дошла, вариант нажали снова, и он считается один раз`() = test { say ->
        val log = captureLog("AssistantQuestions") {
            say(chosen(card("расписание 2бас"), "расписание 2бас"))
            val option = next().second["reply_markup"]!!.jsonObject["inline_keyboard"]!!.jsonArray[0].jsonArray[0].jsonObject["callback_data"]!!.jsonPrimitive.content
            repeat(2) { failures += HttpStatusCode.GatewayTimeout to "" }
            repeat(2) { say(pressed(option)) }
            // Два ответа на нажатия, правка с повтором и правка по второму нажатию.
            repeat(5) { next() }
            silence()
        }
        assertEquals(listOf(null, "расписание 2бас"), log.map { it["choiceOf"]?.jsonPrimitive?.content })
    }

    @Test
    fun `inline – событие об отправке не пришло, и ответ достаётся в личке`() = test { say ->
        val log = captureLog("AssistantQuestions") {
            say(inline("как получить справку"))
            val card = next().second["results"]!!.jsonArray.single().jsonObject
            val button = card["reply_markup"]!!.jsonObject["inline_keyboard"]!!.jsonArray[0].jsonArray[0].jsonObject
            val start = button["url"]!!.jsonPrimitive.content.substringAfter("https://t.me/madi_test_bot?start=")
            assertTrue(Regex("[A-Za-z0-9_-]{1,64}").matches(start), start)
            say(message("/start $start", user = 2))
            next().let { assertNotEquals("editMessageText", it.first); assertEquals("2", it.second["chat_id"]!!.jsonPrimitive.content); assertFalse("Привет" in it.text) }
        }
        // Запись одна: набранное, но не отправленное, не сохраняется.
        assertEquals("как получить справку", log.single()["question"]!!.jsonPrimitive.content)
        // Вопрос написал первый, а ссылку открыл второй.
        assertEquals(bot.askerCode(1), log.single()["asker"]!!.jsonPrimitive.content)

        say(message("/start ask-0"))
        assertContains(next().text, "ещё раз")
        silence()
    }

    @Test
    fun `inline – вопрос без готового ответа отправляется, и бот дописывает ответ в то же сообщение`() = test { say ->
        say(inline("как получить <справку>"))
        val card = next().second["results"]!!.jsonArray.single().jsonObject
        assertEquals("Задать вопрос", card["title"]!!.jsonPrimitive.content)
        assertContains(card["input_message_content"].toString(), "&lt;справку&gt;")
        // Без кнопки Telegram не присылает id сообщения.
        assertEquals(1, card["reply_markup"]!!.jsonObject["inline_keyboard"]!!.jsonArray.size)

        say(chosen(card["id"]!!.jsonPrimitive.content, "как получить <справку>", message = "m0"))
        next().let { assertEquals("editMessageText", it.first); assertContains(it.text, "&lt;справку&gt;") }

        say(chosen(card("расписание 2бас"), "расписание 2бас"))
        val answer = next()
        assertEquals("editMessageText", answer.first)
        assertEquals("m1", answer.second["inline_message_id"]!!.jsonPrimitive.content)
        assertContains(answer.text, "❓ <b>расписание 2бас</b>")
        val option = answer.second["reply_markup"]!!.jsonObject["inline_keyboard"]!!.jsonArray[0].jsonArray[0].jsonObject["callback_data"]!!.jsonPrimitive.content

        say(pressed(option, user = 2))
        assertContains(next().second["text"]!!.jsonPrimitive.content, "тот, кто спросил")
        say(pressed(option, message = "m2"))
        assertContains(next().second["text"]!!.jsonPrimitive.content, "ещё раз")
        silence()

        val log = captureLog("AssistantQuestions") {
            say(pressed(option))
            assertNull(next().second["text"])
            next().let { assertEquals("editMessageText", it.first); assertContains(it.text, "2бАС1") }
        }
        assertEquals("расписание 2бас", log.single()["choiceOf"]!!.jsonPrimitive.content)
    }

    @Test
    fun `inline – по ссылке отвечаем как автору, и вопрос считается один раз`() = test { say ->
        val log = captureLog("AssistantQuestions") {
            val card = card("что завтра")
            say(chosen(card, "что завтра"))
            assertContains(next().text, "115л")
            // У второго группы нет, у пятого – другая.
            for (reader in listOf(2L, OTHER)) {
                say(message("/start $card", user = reader))
                assertContains(next().text, "115л")
                say(message("а кто ведёт?", user = reader))
                assertContains(next().text, "Зая П.П.")
            }
        }
        assertEquals(listOf(1, 2, OTHER).map(bot::askerCode), log.map { it["asker"]!!.jsonPrimitive.content })
    }

    @Test
    fun `inline – по ссылке и варианты отвечают о группе автора, даже если на карточке её ещё не знали`() = test { say ->
        val card = chat.askCard("расписание", 1, null)["id"]!!.jsonPrimitive.content
        say(message("/start $card", user = 2))
        assertContains(next().text, "2бАС1")

        val log = captureLog("AssistantQuestions") {
            val offer = open(card("абракадабра"), OTHER)
            repeat(2) {
                say("""{"update_id":2,"callback_query":{"id":"q","from":{"id":$OTHER},"data":"ask:что завтра","message":{"message_id":$offer,"chat":{"id":$OTHER,"type":"private"}}}}""")
                assertEquals("answerCallbackQuery", next().first)
                assertContains(next().text, "115л")
            }
        }
        assertEquals(listOf(null, "абракадабра", "абракадабра"), log.map { it["choiceOf"]?.jsonPrimitive?.content })
        // Спросил автор, а варианты выбирал открывший.
        assertEquals(listOf(1, OTHER, OTHER).map(bot::askerCode), log.map { it["asker"]!!.jsonPrimitive.content })

        // Группы нет у самого автора – чужую не подставляем, даже если читатель успел спросить о другой.
        mine = null
        val offer = open(chat.askCard("абракадабра", 1, null)["id"]!!.jsonPrimitive.content, 2)
        say(message("расписание 2бАС1 на завтра", user = 2))
        assertContains(next().text, "115л")
        say("""{"update_id":2,"callback_query":{"id":"q","from":{"id":2},"data":"ask:расписание на завтра","message":{"message_id":$offer,"chat":{"id":2,"type":"private"}}}}""")
        assertEquals("answerCallbackQuery", next().first)
        assertContains(next().text, "Назовите её в вопросе")
        say(message("/start ${chat.askCard("что завтра", 1, null)["id"]!!.jsonPrimitive.content}", user = OTHER))
        assertContains(next().text, "Назовите её в вопросе")
        // И прежний разговор не продолжаем: он был не об этом.
        say(message("а кто ведёт?", user = OTHER))
        assertFalse("Зая П.П." in next().text)
    }

    @Test
    fun `inline – отвечаем о той группе, о которой спросили, и только в тот же день`() = test { say ->
        val card = card("что завтра")
        mine = null
        say(chosen(card, "что завтра", message = "d1"))
        assertContains(next().text, "115л")

        // Сервер перезапустили: карточки нет, но она свежая.
        mine = own
        say(chosen("ask-${now.epochSeconds}-0", "что завтра", message = "d2"))
        assertContains(next().text, "115л")

        now = at(23, 55)
        val late = card("что завтра")
        say(chosen(card("расписание 2бас"), "расписание 2бас", message = "d4"))
        next()
        val offer = open(card("расписание 2бас"), 2)
        now += 10.minutes
        say(pressed("ask:что завтра", message = "d4"))
        assertContains(next().second["text"]!!.jsonPrimitive.content, "устарел")
        say("""{"update_id":2,"callback_query":{"id":"q","from":{"id":2},"data":"ask:что завтра","message":{"message_id":$offer,"chat":{"id":2,"type":"private"}}}}""")
        assertEquals("answerCallbackQuery", next().first)
        assertContains(next().text, "устарел")
        say(chosen("assistant-ask", "что завтра", message = "d5"))
        next().let { assertEquals("editMessageText", it.first); assertContains(it.text, "устарел") }
        say(chosen(late, "что завтра", message = "d3"))
        next().let { assertEquals("editMessageText", it.first); assertContains(it.text, "устарел") }
        say(message("/start $late", user = 2))
        assertContains(next().text, "устарел")

        // Полночь наступила, пока собирали ответ.
        onGroupRead = { now += 10.minutes }
        for (send in listOf<suspend (String) -> Unit>({ say(chosen(it, "что завтра", message = "d6")) }, { say(message("/start $it", user = 2)) })) {
            now = at(23, 55)
            send(chat.askCard("что завтра", 1, null)["id"]!!.jsonPrimitive.content)
            assertContains(next().text, "устарел")
        }
        silence()
    }
}
