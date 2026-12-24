package su.spyme.madieasy.server.rollcall

import io.ktor.http.HttpMethod
import kotlinx.datetime.Instant
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import su.spyme.madieasy.server.bot.MaxBot
import su.spyme.madieasy.server.bot.TelegramBot.SendResult
import su.spyme.madieasy.server.bot.escape
import su.spyme.madieasy.server.bot.maxHtml

/** Тем в беседах MAX нет: номер темы всегда 0. */
class MaxChat(private val bot: MaxBot) : ChatBot {
    override val platform = "max"
    override val title = "MAX"
    override val username get() = bot.username.orEmpty()
    override val commandsHint = "Команды в беседе работают, если бот – админ с правами читать и писать сообщения. " +
        "С правом удалять он ещё и убирает команды и старые переклички."

    override suspend fun isAdmin(chatId: Long, userId: Long): Boolean? {
        val answer = bot.call(HttpMethod.Get, "chats/$chatId/members", mapOf("user_ids" to userId))
        // Отказ навсегда – беседы нет или бота лишили прав: управлять ей через него уже нельзя.
        val found = answer.result ?: return if (answer.outcome.settled) false else null
        return found.members().any { it.long("user_id") == userId && (it.flag("is_admin") || it.flag("is_owner")) }
    }

    override suspend fun admins(chatId: Long): List<Long>? =
        bot.call(HttpMethod.Get, "chats/$chatId/members/admins").result?.members()?.filterNot { it.flag("is_bot") }?.mapNotNull { it.long("user_id") }

    override suspend fun chatTitle(chatId: Long): String? = bot.call(HttpMethod.Get, "chats/$chatId").result?.str("title")

    /** MAX засчитывает упоминание, только если текст ссылки – полное имя из профиля. */
    override suspend fun mentions(chatId: Long, people: List<Pair<Long, String>>, short: Boolean): List<String> {
        val profiles = people.chunked(PROFILES_AT_ONCE).flatMap { part ->
            bot.call(HttpMethod.Get, "chats/$chatId/members", mapOf("user_ids" to part.joinToString(",") { it.first.toString() })).result?.members().orEmpty()
        }.associate { it.long("user_id") to listOfNotNull(it.str("first_name"), it.str("last_name")).joinToString(" ").trim() }
        val all = people.map { (id, name) ->
            "<a href=\"max://user/$id\">${escape(profiles[id]?.takeIf { it.isNotEmpty() } ?: name)}</a>"
        }
        // ponytail: кто не влез в одно сообщение, остаётся без упоминания; понадобится больше – слать несколько.
        var length = 0
        val fit = all.takeWhile { length += it.length + 2; length <= MENTIONS_LENGTH }
        return if (fit.size == all.size) all else fit + "и ещё ${all.size - fit.size}"
    }

    override suspend fun send(chatId: Long, threadId: Long, html: String, buttons: List<ChatButton>): Sent =
        post(mapOf("chat_id" to chatId), html, buttons)

    // В MAX у лички с человеком свой номер, отличный от номера человека.
    override suspend fun sendPrivately(userId: Long, html: String): Sent = post(mapOf("user_id" to userId), html, emptyList())

    override suspend fun sendDay(chatId: Long, threadId: Long, html: String, startParam: String): SendResult =
        send(chatId, threadId, maxHtml(html), listOf(ChatButton.Open("Открыть в приложении", startParam))).outcome

    private suspend fun post(to: Map<String, Any>, html: String, buttons: List<ChatButton>): Sent {
        val answer = bot.post(to, html, rows(buttons))
        return Sent(answer.outcome, answer.result?.obj("message")?.obj("body")?.str("mid"))
    }

    override suspend fun edit(chatId: Long, messageId: String, html: String, buttons: List<ChatButton>): SendResult =
        bot.call(HttpMethod.Put, "messages", mapOf("message_id" to messageId), bot.message(html, rows(buttons))).outcome

    override suspend fun delete(chatId: Long, messageId: String): SendResult =
        bot.call(HttpMethod.Delete, "messages", mapOf("message_id" to messageId)).outcome

    /** Список у MAX один на все чаты, поэтому показываем команды лички и беседы. */
    override suspend fun publish(private: List<Pair<String, String>>, group: List<Pair<String, String>>, admins: List<Pair<String, String>>) {
        bot.call(HttpMethod.Patch, "me/commands", body = buildJsonObject {
            putJsonArray("commands") {
                for ((c, d) in (private + admins).distinctBy { it.first }) addJsonObject { put("name", c); put("description", d) }
            }
        })
    }

    private suspend fun rows(buttons: List<ChatButton>): List<List<JsonObject>> = buttons.mapNotNull { b ->
        when (b) {
            is ChatButton.Press -> buildJsonObject { put("type", "callback"); put("text", b.text); put("payload", b.data) }
            is ChatButton.Open -> bot.openApp(b.text, b.startParam)
        }
    }.map { listOf(it) }

    private fun JsonObject.members() = (this["members"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }

    private companion object {
        const val PROFILES_AT_ONCE = 50
        /** Сообщение MAX – до 4000 символов вместе с разметкой; остальное – запас на текст рядом. */
        const val MENTIONS_LENGTH = 3600
    }
}

/** Сообщение боту или нажатие «Начать»; `null` – другое событие, канал или сообщение бота. */
internal fun maxMessage(update: JsonObject): Incoming? = when (update.str("update_type")) {
    "bot_started" -> update.long("chat_id")?.let { Incoming(it, private = true, userId = update.obj("user")?.long("user_id"), text = "/start") }
    "message_created" -> {
        val message = update.obj("message")
        val recipient = message?.obj("recipient")
        val sender = message?.obj("sender")
        val chatId = recipient?.long("chat_id")
        val type = recipient?.str("chat_type")
        if (chatId == null || sender?.flag("is_bot") == true || type != "dialog" && type != "chat") null
        else Incoming(
            chatId = chatId,
            private = type == "dialog",
            userId = sender?.long("user_id"),
            text = message.obj("body")?.str("text")?.trim(),
            messageId = message.obj("body")?.str("mid"),
            sentAt = message.long("timestamp")?.let(Instant::fromEpochMilliseconds),
            replyTo = message.obj("link")?.takeIf { it.str("type") == "reply" }?.obj("sender")
                ?.let { a -> a.long("user_id")?.let { Author(it, a.flag("is_bot")) } },
        )
    }
    else -> null
}

/** Нажатия кнопок и смена состава бесед; сообщения разбирает [maxMessage]. */
suspend fun BotCommands.maxEvent(update: JsonObject, bot: MaxBot) {
    val type = update.str("update_type")
    if (type == "message_callback") {
        val callback = update.obj("callback") ?: return
        val chatId = update.obj("message")?.obj("recipient")?.long("chat_id")
        val text = press(callback.str("payload").orEmpty(), chatId, callback.obj("user")?.long("user_id")) ?: return
        bot.call(HttpMethod.Post, "answers", mapOf("callback_id" to (callback.str("callback_id") ?: return)), buildJsonObject { put("notification", text) })
        return
    }
    val user = update.obj("user")?.long("user_id")
    if (type == "bot_stopped") {
        user?.let { service.io { forgetUser(it) } }
        return
    }
    val chatId = update.long("chat_id") ?: return
    if (update.flag("is_channel")) return
    when (type) {
        // Писать в беседу бот сможет, только когда станет админом, поэтому подсказка – добавившему в личку.
        "bot_added" -> user?.let { service.tell(it, "Меня добавили в беседу. Сделайте меня её админом: без этого я не вижу команд.\n\n${help()}") }
        "bot_removed" -> service.io { leaveChat(chatId, service.now()) }
        "bot_admin_permissions_changed" -> if (update.flag("is_admin")) service.refreshChat(chatId, null)
        "chat_title_changed" -> service.refreshChat(chatId, update.str("title"))
    }
}
