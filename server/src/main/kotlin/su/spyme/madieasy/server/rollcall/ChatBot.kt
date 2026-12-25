package su.spyme.madieasy.server.rollcall

import kotlinx.datetime.Instant
import su.spyme.madieasy.server.bot.TelegramBot.SendResult

/** Кнопка под сообщением, одна в ряду. */
sealed interface ChatButton {
    val text: String

    /** Нажатие придёт боту вместе с [data]. */
    class Press(override val text: String, val data: String) : ChatButton

    /** Откроет мини-приложение на экране [startParam]. */
    class Open(override val text: String, val startParam: String) : ChatButton
}

/** Итог отправки; [messageId] есть, только если сообщение принято. */
class Sent(val outcome: SendResult, val messageId: String?)

/** Кому адресован ответ на сообщение. */
class Author(val id: Long, val isBot: Boolean)

/** Сообщение боту, одинаковое для всех соцсетей. */
class Incoming(
    val chatId: Long,
    val private: Boolean,
    val userId: Long?,
    val text: String?,
    val messageId: String? = null,
    val sentAt: Instant? = null,
    /** Название беседы; `null` – соцсеть не присылает его вместе с сообщением. */
    val title: String? = null,
    val threadId: Long = 0,
    val threadName: String? = null,
    /** Админ пишет от имени беседы: кто он, неизвестно. */
    val anonymous: Boolean = false,
    val replyTo: Author? = null,
)

/**
 * Бот соцсети глазами перекличек. HTML в сообщениях – общее подмножество:
 * `<b>`, `<i>`, `<code>`, ссылки и переносы строк.
 */
interface ChatBot {
    /** Значение колонки `platform` в базе. */
    val platform: String
    /** Название соцсети в текстах для людей. */
    val title: String
    val username: String
    /** Что нужно боту, чтобы видеть команды в беседе. */
    val commandsHint: String

    /** Админ ли [userId] прямо сейчас; `null` – соцсеть не ответила. */
    suspend fun isAdmin(chatId: Long, userId: Long): Boolean?

    /** `null` – соцсеть не ответила или список боту не даёт. */
    suspend fun admins(chatId: Long): List<Long>?

    suspend fun chatTitle(chatId: Long): String?

    /** Упоминания людей (id и имя). [short] – по одной букве, где это возможно: список фамилий занял бы пол-экрана. */
    suspend fun mentions(chatId: Long, people: List<Pair<Long, String>>, short: Boolean): List<String>

    suspend fun send(chatId: Long, threadId: Long, html: String, buttons: List<ChatButton> = emptyList()): Sent

    /** Сообщение человеку в личку. */
    suspend fun sendPrivately(userId: Long, html: String): Sent

    /** Карточка расписания из [su.spyme.madieasy.server.bot.GroupDay] с кнопкой приложения. */
    suspend fun sendDay(chatId: Long, threadId: Long, html: String, startParam: String): SendResult

    /** Заменяет текст и кнопки сообщения. */
    suspend fun edit(chatId: Long, messageId: String, html: String, buttons: List<ChatButton> = emptyList()): SendResult

    suspend fun delete(chatId: Long, messageId: String): SendResult

    /** Подсказки команд в клиенте: в личке, в беседе и для её админов. */
    suspend fun publish(private: List<Pair<String, String>>, group: List<Pair<String, String>>, admins: List<Pair<String, String>>)
}
