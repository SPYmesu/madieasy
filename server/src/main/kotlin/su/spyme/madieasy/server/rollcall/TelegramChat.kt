package su.spyme.madieasy.server.rollcall

import kotlinx.datetime.Instant
import kotlinx.serialization.json.JsonArray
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
import su.spyme.madieasy.server.bot.TelegramBot
import su.spyme.madieasy.server.bot.TelegramBot.SendResult
import su.spyme.madieasy.server.bot.escape
import su.spyme.madieasy.server.bot.openAppLink

internal fun JsonObject.obj(key: String) = this[key] as? JsonObject
internal fun JsonObject.str(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull
internal fun JsonObject.long(key: String) = (this[key] as? JsonPrimitive)?.longOrNull
internal fun JsonObject.flag(key: String) = (this[key] as? JsonPrimitive)?.booleanOrNull == true

class TelegramChat(private val bot: TelegramBot) : ChatBot {
    override val platform = "telegram"
    override val title = "Telegram"
    override val username get() = bot.username
    override val commandsHint = "Можно спросить и обычными словами: <i>что завтра</i>, <i>где физика</i>, <i>когда каникулы</i>. В беседе упомяните меня.\n\n" +
        "Команды с точкой работают, если бот – админ беседы."

    override suspend fun isAdmin(chatId: Long, userId: Long): Boolean? {
        val member = bot.call("getChatMember", buildJsonObject { put("chat_id", chatId); put("user_id", userId) })
        // Отказ навсегда – беседы или человека в ней нет.
        if (member.result == null) return if (member.outcome.settled) false else null
        return (member.result as? JsonObject)?.str("status") in ADMIN_STATUSES
    }

    override suspend fun admins(chatId: Long): List<Long>? =
        (bot.call("getChatAdministrators", buildJsonObject { put("chat_id", chatId) }).result as? JsonArray)
            ?.mapNotNull { (it as? JsonObject)?.obj("user")?.long("id") }

    // Название приходит с каждым сообщением беседы.
    override suspend fun chatTitle(chatId: Long): String? = null

    override suspend fun mentions(chatId: Long, people: List<Pair<Long, String>>, short: Boolean): List<String> = people.map { (id, name) ->
        val words = name.split(' ').filter { it.isNotEmpty() }
        val text = if (short) (words.getOrNull(1) ?: words.firstOrNull() ?: "?").take(1) else name
        "<a href=\"tg://user?id=$id\">${escape(text)}</a>"
    }

    override suspend fun send(chatId: Long, threadId: Long, html: String, buttons: List<ChatButton>): Sent {
        val result = bot.call("sendMessage", buildJsonObject {
            put("chat_id", chatId)
            if (threadId != 0L) put("message_thread_id", threadId)
            put("text", html)
            put("parse_mode", "HTML")
            keyboard(buttons)
        })
        return Sent(result.outcome, result.messageId?.toString())
    }

    // Личный чат с человеком и сам человек – один и тот же id.
    override suspend fun sendPrivately(userId: Long, html: String): Sent = send(userId, 0, html)

    override suspend fun sendDay(chatId: Long, threadId: Long, html: String, startParam: String): SendResult =
        bot.call("sendRichMessage", buildJsonObject {
            put("chat_id", chatId)
            if (threadId != 0L) put("message_thread_id", threadId)
            putJsonObject("rich_message") {
                put("html", html)
                put("skip_entity_detection", true)
            }
            keyboard(listOf(ChatButton.Open("Открыть в приложении", startParam)))
        }).outcome

    override suspend fun edit(chatId: Long, messageId: String, html: String, buttons: List<ChatButton>): SendResult =
        bot.call("editMessageText", buildJsonObject {
            put("chat_id", chatId)
            put("message_id", messageId.toLong())
            put("text", html)
            put("parse_mode", "HTML")
            keyboard(buttons)
        }).outcome

    override suspend fun delete(chatId: Long, messageId: String): SendResult =
        bot.call("deleteMessage", buildJsonObject { put("chat_id", chatId); put("message_id", messageId.toLong()) }).outcome

    /** Telegram допускает в командах только латиницу. */
    override suspend fun publish(private: List<Pair<String, String>>, group: List<Pair<String, String>>, admins: List<Pair<String, String>>) {
        for ((scope, commands) in listOf("all_private_chats" to private, "all_group_chats" to group, "all_chat_administrators" to admins)) {
            bot.call("setMyCommands", buildJsonObject {
                putJsonObject("scope") { put("type", scope) }
                putJsonArray("commands") { for ((c, d) in commands) addJsonObject { put("command", c); put("description", d) } }
            })
        }
    }

    private fun JsonObjectBuilder.keyboard(buttons: List<ChatButton>) {
        if (buttons.isNotEmpty()) putJsonObject("reply_markup") {
            putJsonArray("inline_keyboard") {
                for (b in buttons) addJsonArray {
                    addJsonObject {
                        put("text", b.text)
                        when (b) {
                            is ChatButton.Press -> put("callback_data", b.data)
                            is ChatButton.Open -> put("url", openAppLink(bot, b.startParam))
                        }
                    }
                }
            }
        }
    }
}

private val ADMIN_STATUSES = setOf("creator", "administrator")
private val GONE = setOf("left", "kicked")

/** false – сообщение не наше, его обработает `/start` и остальной бот. */
suspend fun BotCommands.telegramMessage(message: JsonObject): Boolean {
    val chat = message.obj("chat") ?: return false
    val chatId = chat.long("id") ?: return false
    message.long("migrate_to_chat_id")?.let { to ->
        service.io { migrateChat(chatId, to) }
        return true
    }
    // О переезде Telegram пишет в обе беседы: потеряется одно событие, перенесёт второе.
    message.long("migrate_from_chat_id")?.let { from ->
        service.io { migrateChat(from, chatId) }
        return true
    }
    val reply = message.obj("reply_to_message")
    val topicCreated = reply?.obj("forum_topic_created")
    return message(Incoming(
        chatId = chatId,
        private = chat.str("type") == "private",
        userId = message.obj("from")?.long("id"),
        text = message.str("text"),
        messageId = message.str("message_id"),
        sentAt = message.long("date")?.let(Instant::fromEpochSeconds),
        title = chat.str("title").orEmpty(),
        threadId = if (message.flag("is_topic_message")) message.long("message_thread_id") ?: 0 else 0,
        threadName = topicCreated?.str("name"),
        anonymous = message.obj("sender_chat")?.long("id") == chatId,
        // В теме каждое сообщение – ответ на её создание; это не ответ человеку.
        replyTo = reply?.takeIf { topicCreated == null }?.obj("from")?.let { a -> a.long("id")?.let { Author(it, a.flag("is_bot")) } },
    ))
}

suspend fun BotCommands.telegramCallback(query: JsonObject, bot: TelegramBot) {
    val id = query.str("id") ?: return
    val text = press(query.str("data").orEmpty(), query.obj("message")?.obj("chat")?.long("id"), query.obj("from")?.long("id"))
    bot.call("answerCallbackQuery", buildJsonObject {
        put("callback_query_id", id)
        text?.let { put("text", it) }
    })
}

/** `my_chat_member` ([own]) – бота добавили, убрали или заблокировали; `chat_member` – сменился админ. */
suspend fun BotCommands.telegramMembership(update: JsonObject, own: Boolean) {
    val chat = update.obj("chat") ?: return
    val chatId = chat.long("id") ?: return
    val now = update.obj("new_chat_member")?.str("status")
    val before = update.obj("old_chat_member")?.str("status")
    when {
        chat.str("type") == "channel" -> return
        chat.str("type") == "private" -> if (own && now == "kicked") service.io { forgetUser(chatId) }
        own && now in GONE -> service.io { leaveChat(chatId, service.now()) }
        own || now in ADMIN_STATUSES || before in ADMIN_STATUSES -> service.refreshChat(chatId, chat.str("title").orEmpty())
    }
}
