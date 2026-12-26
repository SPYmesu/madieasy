package su.spyme.madieasy.server.bot

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.datetime.Clock
import kotlinx.datetime.Instant
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonArray
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.slf4j.LoggerFactory
import su.spyme.madieasy.server.assistant.Ask
import su.spyme.madieasy.server.assistant.Assistant
import su.spyme.madieasy.server.assistant.Dialog
import su.spyme.madieasy.server.assistant.Reply
import su.spyme.madieasy.server.rollcall.GroupRef
import su.spyme.madieasy.server.rollcall.parseCommand
import java.util.UUID
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

private fun JsonObject.obj(key: String) = this[key] as? JsonObject
private fun JsonObject.str(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull
private fun JsonObject.long(key: String) = (this[key] as? JsonPrimitive)?.longOrNull

/**
 * [Assistant] в Telegram: личка, упоминание в беседе, inline и кнопки вариантов. Здесь живёт
 * память разговора – своя у каждого человека в каждом чате и только в памяти процесса.
 */
class AssistantChat(
    private val assistant: Assistant,
    private val bot: TelegramBot,
    private val userGroup: suspend (Long) -> GroupRef?,
    private val chatGroup: suspend (Long) -> GroupRef?,
    private val retryPause: Duration = 5.seconds,
    private val now: () -> Instant = { Clock.System.now() },
) {
    private val log = LoggerFactory.getLogger(AssistantChat::class.java)

    /** Давние записи вытесняются. */
    private class Recent<K, V> : LinkedHashMap<K, V>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<K, V>) = size > MAX_DIALOGS
    }

    /** Чат и человек → разговор. */
    private val dialogs = Recent<Pair<Long, Long>, Dialog>()

    /** Вопрос, на который предложили варианты: нажатый покажет, что имели в виду. [card] и [dialog] – если вопрос с карточки: читатель за это время мог заговорить о своём. */
    private class Offer(val question: String, val card: Card?, val dialog: Dialog?, val at: Instant)

    /** Чат и сообщение с вариантами → вопрос. */
    private val offered = Recent<Pair<Long, Long>, Offer>()

    private interface Aged { val at: Instant }

    /** Вопрос из строки ввода и группа спросившего на тот момент: отвечаем позже, и она может смениться. */
    private class Card(val userId: Long, val question: String, val group: GroupRef?, override val at: Instant) : Aged {
        /**
         * Что уже в статистике: нажатый вариант, пусто – сам вопрос. Ответ собирают не раз: в чате, в личке
         * для каждого, кто перешёл по ссылке, и снова, если правка не дошла.
         */
        val counted = HashSet<String>()

        /** Ответы собираем по одному, иначе вопрос посчитали бы дважды. */
        val turn = Mutex()
    }

    /** Карточка, отправленная в чат. */
    private class Asked(val card: Card, @Volatile override var at: Instant) : Aged {
        /** Правки одного сообщения идут по очереди, иначе запоздалый ответ затёр бы более новый. Остальное меняют под ним. */
        val turn = Mutex()
        var dialog: Dialog? = null

        /** На что уже ответили в сообщении, как в [Card.counted]. */
        var answered: String? = null
    }

    /** Код карточки → вопрос. Их создаёт каждый набор текста, поэтому отправленные лежат отдельно: эти их вытеснили бы. */
    private val cards = Recent<String, Card>()

    /** Inline-id отправленного сообщения → вопрос. */
    private val asked = Recent<String, Asked>()

    private fun dialog(chatId: Long, userId: Long): Dialog? = synchronized(dialogs) { dialogs[chatId to userId] }
        ?.takeIf { now() - it.at <= Assistant.DIALOG_LIFETIME }

    /** Куда и кому отвечать. */
    private class Place(val chatId: Long, val userId: Long, val private: Boolean, val threadId: Long?, val messageId: Long?)

    private fun place(message: JsonObject, user: JsonObject?): Place? {
        val chat = message.obj("chat") ?: return null
        return Place(
            chat.long("id") ?: return null, user?.long("id") ?: return null, chat.str("type") == "private",
            message.long("message_thread_id")?.takeIf { (message["is_topic_message"] as? JsonPrimitive)?.booleanOrNull == true }, message.long("message_id"),
        )
    }

    /** Вопрос текстом: не команда («.пв» ответом на перекличку – тоже команда); карточка, отправленная через самого бота, – не вопрос. */
    private fun question(message: JsonObject): String? = message.str("text")
        ?.takeIf { message.obj("via_bot") == null && !it.startsWith("/") && parseCommand(it, bot.username) == null }

    /** true – сообщение беседы обращено к боту: упоминание или ответ ему посреди разговора. */
    suspend fun inGroup(message: JsonObject): Boolean {
        val place = place(message, message.obj("from"))?.takeIf { !it.private } ?: return false
        val text = question(message) ?: return false
        val mention = Regex("@${Regex.escape(bot.username)}(?![A-Za-z0-9_])", RegexOption.IGNORE_CASE)
        // Ответ без упоминания – только если человек уже говорил с ботом: на перекличку тоже отвечают.
        val toBot = message.obj("reply_to_message")?.obj("from")?.str("username").equals(bot.username, ignoreCase = true)
        if (!mention.containsMatchIn(text) && !(toBot && dialog(place.chatId, place.userId) != null)) return false
        if (!stale(message)) ask(place, mention.replace(text, " "))
        return true
    }

    suspend fun inPrivate(message: JsonObject) {
        val place = place(message, message.obj("from"))?.takeIf { it.private } ?: return
        val text = question(message) ?: return
        if (!stale(message)) ask(place, text)
    }

    /** Кнопка [askCard]: человек перешёл по ней в личку, и ответ приходит сюда. false – `/start` без вопроса. */
    suspend fun start(message: JsonObject): Boolean {
        val key = message.str("text")?.takeIf { it.startsWith("/start $CARD") }?.removePrefix("/start ") ?: return false
        val place = place(message, message.obj("from"))?.takeIf { it.private } ?: return false
        val card = cards.recall(key)
        if (card == null) send(place, Reply(TOO_LATE, null)) else ask(place, card.question, from = card)
        return true
    }

    /** После простоя Telegram досылает накопившееся: «следующая пара» часовой давности уже не нужна. */
    private fun stale(message: JsonObject) = message.long("date")?.let { now().epochSeconds - it > STALE_SECONDS } == true

    /** Нажатый вариант – тот же вопрос; false – кнопка не наша. */
    suspend fun callback(query: JsonObject): Boolean {
        val text = query.str("data")?.takeIf { it.startsWith(OPTION) }?.removePrefix(OPTION) ?: return false
        query.str("inline_message_id")?.let { inlineOption(query, it, text); return true }
        bot.call("answerCallbackQuery", buildJsonObject { put("callback_query_id", query.str("id")) })
        query.obj("message")?.let { place(it, query.obj("from")) }?.let { ask(it, text, choice = true) }
        return true
    }

    /** «Завтра» на карточке, пролежавшей до полуночи, – уже другой день. */
    private fun sameDay(at: Instant) = now().toLocalDateTime(MOSCOW_TZ).date == at.toLocalDateTime(MOSCOW_TZ).date

    /** Ответ на вопрос с карточки, если он ещё о том же дне: полночь могла наступить и пока он собирался. */
    private suspend fun ifSameDay(card: Card, answer: suspend () -> Reply): Reply =
        (if (sameDay(card.at)) answer() else null)?.takeIf { sameDay(card.at) } ?: Reply(TOO_LATE, null)

    /** [from] – перешли по ссылке с карточки: вопрос не этого человека, а её автора, и отвечаем как ему. */
    private suspend fun ask(place: Place, text: String, choice: Boolean = false, from: Card? = null) {
        val key = place.chatId to place.userId
        val offer = place.messageId?.takeIf { choice }?.let { id ->
            synchronized(dialogs) { offered[place.chatId to id]?.takeIf { now() - it.at <= Assistant.DIALOG_LIFETIME } }
        }
        val card = from ?: offer?.card
        val saved = if (card != null) group(card) else runCatching { if (place.private) userGroup(place.userId) else chatGroup(place.chatId) }
            .onFailure { if (it is CancellationException) throw it }
        val group = saved.getOrNull()
        val hint = if (saved.isFailure || (card != null && card.userId != place.userId)) NAME_GROUP
        else if (place.private) "Напишите её после команды, и я запомню: <code>/setgroup 2бАС1</code>"
        else "Её выбирает админ беседы: <code>/setgroup 2бАС1</code>"
        val ask = Ask(text, group, if (card == null) dialog(place.chatId, place.userId) else offer?.dialog, hint, if (place.private) "private" else "group",
            // Вариант выбирает уже тот, кто открыл ссылку.
            asker = bot.askerCode(from?.userId ?: place.userId),
            choiceOf = offer?.question)
        val reply = when {
            card == null -> assistant.reply(ask)
            from == null -> ifSameDay(card) { assistant.reply(ask) }
            else -> ifSameDay(card) { card.reply("", ask) }
        }
        // Продолжат – тоже о группе автора карточки.
        val next = if (card == null) reply.dialog else reply.dialog?.let { it.copy(group = it.group ?: group) }
        synchronized(dialogs) {
            dialogs.values.removeAll { now() - it.at > Assistant.DIALOG_LIFETIME }
            // Прежний разговор вопрос с карточки обрывает.
            if (card != null) dialogs -= key
            next?.let { dialogs[key] = it }
        }
        val sent = send(place, reply)
        if (sent != null && reply.options.isNotEmpty()) synchronized(dialogs) {
            offered.values.removeAll { now() - it.at > Assistant.DIALOG_LIFETIME }
            offered[place.chatId to sent] = Offer(text, card, next.takeIf { card != null }, now())
        }
    }

    /** Id отправленного сообщения; null – не отправилось. */
    private suspend fun send(place: Place, reply: Reply): Long? {
        val result = bot.call(if (reply.rich) "sendRichMessage" else "sendMessage", buildJsonObject {
            put("chat_id", place.chatId)
            place.threadId?.let { put("message_thread_id", it) }
            if (!place.private) place.messageId?.let { id ->
                putJsonObject("reply_parameters") { put("message_id", id); put("allow_sending_without_reply", true) }
            }
            content(reply)
            keyboard(reply)?.let { put("reply_markup", it) }
        })
        return (result.result as? JsonObject)?.long("message_id")
    }

    /** [question] – повторить вопрос над ответом: в чужом чате иначе не видно, на что бот отвечает. */
    private fun JsonObjectBuilder.content(reply: Reply, textKey: String = "text", question: String? = null) {
        val asked = question?.let { "❓ <b>${escape(it)}</b>" }
        if (reply.rich) putJsonObject("rich_message") { put("html", asked?.let { "<p>$it</p>" }.orEmpty() + reply.html); put("skip_entity_detection", true) }
        else {
            put(textKey, fit(listOfNotNull(asked, reply.html).joinToString("\n\n")))
            put("parse_mode", "HTML")
            putJsonObject("link_preview_options") { put("is_disabled", true) }
        }
    }

    private fun keyboard(reply: Reply): JsonObject? {
        val options = reply.options.filter { (OPTION + it.ask).toByteArray().size <= MAX_CALLBACK }
        if (options.isEmpty()) return reply.startParam?.let { openAppKeyboard(bot, it) }
        return buildJsonObject {
            putJsonArray("inline_keyboard") {
                for (o in options) addJsonArray { addJsonObject { put("text", o.text.take(MAX_BUTTON)); put("callback_data", OPTION + o.ask) } }
            }
        }
    }

    class Inline(val article: JsonObject?, val button: Pair<String, String>?)

    private suspend fun group(card: Card) = card.group?.let { Result.success(it) } ?: ownGroup(card.userId)

    suspend fun ownGroup(userId: Long): Result<GroupRef?> = runCatching { userGroup(userId) }.onFailure { if (it is CancellationException) throw it }

    /** Карточка с ответом; `null` – это не вопрос, а, например, начало имени группы. */
    suspend fun inline(text: String, own: Result<GroupRef?>): Inline? {
        if (text.isBlank()) return null
        // База недоступна – остаётся обычный поиск групп.
        val group = own.getOrElse { return null }
        if (!assistant.recognizes(text, group)) return null
        val reply = assistant.reply(Ask(text, group, source = "inline", preview = true))
        if (reply.needsGroup) return Inline(null, "Выбрать свою группу" to START_SET_GROUP)
        // Кнопок-вариантов в чужом чате нет: выбирать некому.
        if (reply.options.isNotEmpty()) return null
        return Inline(buildJsonObject {
            put("type", "article")
            put("id", ANSWERED)
            put("title", text.trim().replaceFirstChar(Char::uppercase) + (group?.let { " – ${it.name}" } ?: ""))
            put("description", reply.html.replace(Regex("<[^>]+>"), " ").replace(Regex("\\s+"), " ")
                .replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&").trim().take(120))
            putJsonObject("input_message_content") { content(reply, "message_text", text.trim()) }
            reply.startParam?.let { put("reply_markup", openAppKeyboard(bot, it)) }
        }, null)
    }

    /**
     * Карточка для вопроса, на который сразу ответа нет: отправят – ответ допишет [chosen]. Доставку этого
     * события Telegram не обещает, поэтому ответ можно получить и в личке. Дописывать его по нажатию нельзя:
     * чья это кнопка, не проверить, и ею правили бы чужие сообщения. Без кнопки не было бы и id сообщения.
     * [group] – группа спросившего; `null` – нет или пока не известна.
     */
    fun askCard(text: String, userId: Long, group: GroupRef?): JsonObject = buildJsonObject {
        val at = now()
        val key = "$CARD${at.epochSeconds}-${UUID.randomUUID()}"
        cards.remember(key) { Card(userId, text, group, at) }
        put("type", "article")
        put("id", key)
        put("title", "Задать вопрос")
        put("description", text)
        putJsonObject("input_message_content") { content(Reply("⏳ Ищу ответ…", null), "message_text", text) }
        putJsonObject("reply_markup") {
            putJsonArray("inline_keyboard") {
                addJsonArray { addJsonObject { put("text", "Ответ в личке"); put("url", "https://t.me/${bot.username}?start=$key") } }
            }
        }
    }

    /** Карточку отправили в чат: вопрос – в статистику, на заданный через [askCard] – ответ. false – карточка не наша. */
    suspend fun chosen(result: JsonObject): Boolean {
        val id = result.str("result_id")?.takeIf { it == ANSWERED || it == OLD_ASK || it.startsWith(CARD) } ?: return false
        val userId = result.obj("from")?.long("id") ?: return true
        val question = result.str("query")?.trim().orEmpty()
        val messageId = result.str("inline_message_id")
        if (id == ANSWERED || messageId == null) {
            inlineReply(Asked(Card(userId, question, null, now()), now()))
            return true
        }
        val source = asked.recall(messageId) ?: run {
            // После перезапуска карточки в памяти нет, но когда её набрали, видно по коду.
            val at = id.removePrefix(CARD).substringBefore('-').toLongOrNull()?.let(Instant::fromEpochSeconds)
                ?.takeIf { now() - it <= Assistant.DIALOG_LIFETIME && sameDay(it) }
            at?.let { asked.remember(messageId) { Asked(cards.recall(id) ?: Card(userId, question, null, it), now()) } }
        }
        if (source == null) edit(messageId, question, Reply(TOO_LATE, null)) else complete(messageId, source)
        return true
    }

    private fun <V : Aged> Recent<String, V>.remember(key: String, create: () -> V): V = synchronized(dialogs) {
        values.removeAll { now() - it.at > Assistant.DIALOG_LIFETIME }
        getOrPut(key, create)
    }

    private fun <V : Aged> Recent<String, V>.recall(key: String): V? = synchronized(dialogs) { this[key] }?.takeIf { now() - it.at <= Assistant.DIALOG_LIFETIME }

    private suspend fun inlineOption(query: JsonObject, messageId: String, text: String) {
        val userId = query.obj("from")?.long("id")
        val source = asked.recall(messageId)
        val refusal = when {
            source == null || !sameDay(source.card.at) -> TOO_LATE
            source.card.userId != userId -> "Вариант выбирает тот, кто спросил."
            else -> null
        }
        bot.call("answerCallbackQuery", buildJsonObject {
            put("callback_query_id", query.str("id"))
            refusal?.let { put("text", it); put("show_alert", true) }
        })
        if (refusal != null || source == null) return
        complete(messageId, source, text)
    }

    private suspend fun inlineReply(source: Asked, option: String? = null): Reply {
        val card = source.card
        val saved = group(card)
        val hint = if (saved.isFailure) NAME_GROUP else "Напишите её мне в личку: <code>/setgroup 2бАС1</code>"
        return card.reply(option.orEmpty(), Ask(
            option ?: card.question, saved.getOrNull(), source.dialog?.takeIf { option != null }, hint, "inline",
            card.question.takeIf { option != null }, bot.askerCode(card.userId),
        ))
    }

    /** Ответ, который попадёт в статистику один раз на карточку; [key] – как в [Card.counted]. */
    private suspend fun Card.reply(key: String, ask: Ask): Reply = turn.withLock {
        assistant.reply(ask.copy(preview = key in counted)).also { counted += key }
    }

    /** Дописывает ответ в сообщение с вопросом. Сбой тоже надо показать: иначе в чате навсегда осталось бы «Ищу ответ…». */
    private suspend fun complete(messageId: String, asked: Asked, option: String? = null) = asked.turn.withLock {
        // Нажать могли дважды.
        if (if (option == null) asked.answered != null else asked.answered == option) return@withLock
        val question = asked.card.question
        val failed = Reply("Не получилось ответить. Задайте вопрос ещё раз чуть позже.", null)
        val reply = runCatching { ifSameDay(asked.card) { inlineReply(asked, option) } }.getOrElse { e ->
            if (e is CancellationException) throw e
            log.warn("Ответ на inline-вопрос не собрался: ${e.javaClass.simpleName}")
            failed
        }
        if (reply.options.isNotEmpty()) asked.dialog = reply.dialog
        asked.at = now()
        var result = edit(messageId, question, reply)
        if (result == TelegramBot.SendResult.FAILED || result == TelegramBot.SendResult.UNCLEAR) {
            delay(retryPause)
            val retried = edit(messageId, question, reply)
            // Отказ повтору не значит, что не дошла и первая правка.
            if (result == TelegramBot.SendResult.FAILED || retried != TelegramBot.SendResult.FAILED) result = retried
        }
        when (result) {
            TelegramBot.SendResult.OK -> if (reply !== failed) asked.answered = option.orEmpty()
            // Не принял разметку ответа или так и не ответил на повтор.
            TelegramBot.SendResult.REJECTED, TelegramBot.SendResult.FAILED -> edit(messageId, question, failed)
            // Ответ мог и дойти – не затираем.
            TelegramBot.SendResult.UNCLEAR, TelegramBot.SendResult.FORBIDDEN -> Unit
        }
    }

    private suspend fun edit(messageId: String, question: String, reply: Reply) = bot.call("editMessageText", buildJsonObject {
        put("inline_message_id", messageId)
        content(reply, question = question)
        keyboard(reply)?.let { put("reply_markup", it) }
    }).outcome

    internal companion object {
        const val OPTION = "ask:"
        /** Начало кода карточки. Он же параметр `/start`: там можно только буквы, цифры, `_` и `-`. */
        const val CARD = "ask-"

        /** Id карточки с готовым ответом; у карточки с вопросом это её код. */
        const val ANSWERED = "assistant"

        /** Такой id был у карточек с вопросом в 1.2.1: отправленной во время обновления ответим, что она устарела. */
        const val OLD_ASK = "assistant-ask"
        const val MAX_DIALOGS = 5000
        private const val TOO_LATE = "Этот вопрос устарел. Задайте его ещё раз."
        private const val NAME_GROUP = "Назовите её в вопросе: <i>расписание 2бАС1 на завтра</i>."
        const val STALE_SECONDS = 600L

        // Пределы Telegram.
        const val MAX_CALLBACK = 64
        const val MAX_BUTTON = 100
        const val MAX_MESSAGE = 4000

        private val TAG = Regex("<(/?)([a-z-]+)[^>]*>")

        /** Лишнее срезаем целыми строками; оставшиеся открытыми теги закрываем – иначе Telegram не примет. */
        fun fit(html: String): String {
            if (html.length <= MAX_MESSAGE) return html
            var size = 0
            val cut = html.lines().takeWhile { size += it.length + 1; size <= MAX_MESSAGE }.joinToString("\n")
            val open = ArrayList<String>()
            for (tag in TAG.findAll(cut)) if (tag.groupValues[1].isEmpty()) open += tag.groupValues[2] else open.removeLastOrNull()
            return cut + open.asReversed().joinToString("") { "</$it>" } + "\n…"
        }
    }
}
