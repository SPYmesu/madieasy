package su.spyme.madieasy.server.rollcall

import kotlinx.coroutines.CancellationException
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.plus
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.slf4j.LoggerFactory
import su.spyme.madieasy.server.bot.GroupSchedules
import su.spyme.madieasy.server.bot.TelegramBot
import su.spyme.madieasy.server.bot.escape
import su.spyme.madieasy.server.bot.openAppKeyboard

private fun JsonObject.obj(key: String) = this[key] as? JsonObject
private fun JsonObject.str(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull
private fun JsonObject.long(key: String) = (this[key] as? JsonPrimitive)?.longOrNull
private fun JsonObject.flag(key: String) = (this[key] as? JsonPrimitive)?.booleanOrNull == true

internal data class Command(val name: String, val args: String)

/** «.п текст», «/setgroup@madieasy_bot 2бАС1»; `null` – не команда или команда другому боту. */
internal fun parseCommand(text: String, username: String): Command? {
    if (text.length < 2 || text[0] != '/' && text[0] != '.') return null
    val head = text.takeWhile { !it.isWhitespace() }
    val name = head.drop(1).substringBefore('@').lowercase()
    if (name.isEmpty() || !name[0].isLetter()) return null
    if ('@' in head && !head.substringAfter('@').equals(username, ignoreCase = true)) return null
    return Command(name, text.drop(head.length).trim())
}

/** Дата «дд.мм.гггг» в разумных пределах. */
internal fun parseBirthdate(raw: String, today: LocalDate): LocalDate? {
    val (d, m, y) = Regex("""(\d{1,2})\.(\d{1,2})\.(\d{4})""").matchEntire(raw.trim())?.destructured ?: return null
    return runCatching { LocalDate(y.toInt(), m.toInt(), d.toInt()) }.getOrNull()?.takeIf { it.year >= 1920 && it < today }
}

/** «Фамилия Имя»: хотя бы два слова, в сообщение и список должно влезать. */
internal fun validName(raw: String): String? =
    raw.trim().replace(Regex("\\s+"), " ").takeIf { it.length <= 100 && it.split(' ').size >= 2 }

/** `rollcall--100123` – экран переклички этой беседы в webapp (`main.js`). */
internal fun rollcallStartParam(chatId: Long? = null) = if (chatId == null) "rollcall" else "rollcall-$chatId"

private val log = LoggerFactory.getLogger(BotCommands::class.java)

/** Команды бота в беседах и личке. Нажатия кнопок – [callback], смена состава – [membership]. */
class BotCommands(private val service: RollcallService, private val bot: TelegramBot, private val days: GroupSchedules) {

    /** false – сообщение не наше, его обработает `/start` и остальной бот. */
    suspend fun message(message: JsonObject): Boolean {
        val chat = message.obj("chat") ?: return false
        val chatId = chat.long("id") ?: return false
        message.long("migrate_to_chat_id")?.let { to ->
            service.io { migrateChat(chatId, to) }
            return true
        }
        val userId = message.obj("from")?.long("id")
        val private = chat.str("type") == "private"
        // База недоступна – /start и остальное должны отвечать и без этой отметки.
        if (private && userId != null) runCatching { service.io { rememberUser(userId) } }
            .onFailure { if (it is CancellationException) throw it else log.warn("Не запомнил написавшего в личку: ${it.message}") }
        val command = message.str("text")?.let { parseCommand(it, bot.username) } ?: return !private
        // После простоя Telegram досылает накопившееся: перекличка на вчерашнюю пару никому не нужна.
        if (message.long("date")?.let { service.now().epochSeconds - it > STALE_SECONDS } == true) return true
        return if (private) privateCommand(chatId, userId ?: return false, command)
        else {
            groupCommand(chatId, chat.str("title").orEmpty(), message, command)
            true
        }
    }

    private suspend fun privateCommand(chatId: Long, userId: Long, command: Command): Boolean {
        when (command.name) {
            "settings", "настройки" -> reporting(chatId, 0) {
                val chats = service.chatsOf(userId)
                if (chats.isEmpty()) service.say(chatId, 0, NO_CHATS)
                else service.say(
                    chatId, 0, "Настройки перекличек, список студентов и история – в приложении.",
                    openAppKeyboard(bot, rollcallStartParam(chats.singleOrNull()?.id), "Открыть настройки"),
                )
            }
            "setgroup", "группа" -> chooseGroup(chatId, 0, command.args, "/setgroup") { g -> service.io { setUserGroup(userId, g) } }
            "tomorrow", "завтра" -> sendTomorrow(chatId, 0, service.io { userGroup(userId) })
            "help", "помощь" -> service.say(chatId, 0, HELP)
            else -> return false
        }
        return true
    }

    private suspend fun groupCommand(chatId: Long, title: String, message: JsonObject, command: Command) {
        val thread = if (message.flag("is_topic_message")) message.long("message_thread_id") ?: 0 else 0
        // Доступно всем в беседе.
        when (command.name) {
            "tomorrow", "завтра" -> return sendTomorrow(chatId, thread, service.io { chat(chatId) }?.settings?.group)
            "help", "помощь", "start" -> { service.say(chatId, thread, HELP); return }
        }
        if (command.name !in ADMIN_COMMANDS) return
        // Анонимный админ пишет от имени беседы: кто он, Telegram не говорит, итог прислать некому.
        if (message.obj("sender_chat")?.long("id") == chatId) {
            service.say(chatId, thread, "Вы пишете анонимно, от имени беседы. Отключите анонимность в правах админа и повторите команду.")
            return
        }
        val userId = message.obj("from")?.long("id") ?: return
        val saved = service.io { chat(chatId) }
        // Telegram не ответил – верим сохранённому списку: команда меняет беседу, но данных не открывает.
        if (!(service.isAdmin(chatId, userId) ?: (saved != null && userId in saved.admins))) return
        val chat = (if (saved == null || userId !in saved.admins || saved.title != title) service.refreshChat(chatId, title) else saved) ?: saved ?: return
        rememberThread(chatId, thread, message)
        val messageId = message.long("message_id")

        when (command.name) {
            "rollcall", "перекличка", "п" -> {
                reporting(chatId, thread) {
                    val r = service.start(chat, thread, userId, command.args.take(MAX_TEXT), null)
                    // Тема первой переклички – для запусков из приложения, пока там не выбрали другую.
                    service.io { updateSettings(chatId) { it.copy(threadId = it.threadId ?: thread) } }
                    service.linkToCurrentLesson(chat, r)
                    service.delete(chatId, messageId)
                }
            }
            "rollcallstop", "перекличкавсё", "перекличкавсе", "пв" -> {
                val active = service.io { activeRollcall(chatId, thread) }
                if (active == null) service.say(chatId, thread, "Здесь нет активной переклички.")
                else {
                    service.delete(chatId, messageId)
                    service.finish(active)
                }
            }
            "all", "позвать", "все" -> {
                val students = service.io { students(chatId) }
                service.say(chatId, thread, if (students.isEmpty()) NO_STUDENTS else tagAll(students.map { it.userId to it.name }))
            }
            "ignore", "игнор" -> service.io { activeRollcall(chatId, thread) }?.let {
                service.delete(chatId, messageId)
                service.remindSilent(it)
            }
            "student", "студент", "с" -> addStudent(chatId, thread, message, command.args)
            "settings", "настройки" -> service.say(
                chatId, thread, "Настройки, студенты и история перекличек – в приложении. Если раздел не открылся, сначала напишите мне в личку.",
                openAppKeyboard(bot, rollcallStartParam(chatId), "Открыть настройки"),
            )
            "setgroup", "группа" -> chooseGroup(chatId, thread, command.args, "/setgroup") { g ->
                service.io { updateSettings(chatId) { it.copy(group = g) } }
            }
            "morning", "утро" -> morning(chat, thread, command.args.lowercase())
        }
    }

    /** Темы Telegram не перечисляет, поэтому для выбора в приложении запоминаем те, где пишут команды. */
    private suspend fun rememberThread(chatId: Long, thread: Long, message: JsonObject) {
        if (thread == 0L) return
        val name = message.obj("reply_to_message")?.obj("forum_topic_created")?.str("name")
        service.io {
            updateSettings(chatId) { s ->
                s.copy(topics = s.topics + (thread to (name ?: s.topics[thread] ?: "Тема $thread")))
            }
        }
    }

    private suspend fun addStudent(chatId: Long, thread: Long, message: JsonObject, args: String) {
        // В теме каждое сообщение – ответ на её создание; это не ответ студенту.
        val target = message.obj("reply_to_message")?.takeIf { it.obj("forum_topic_created") == null }?.obj("from")
        // Дата не обязательна: «.студент Иванов Иван». Начинается с цифры – значит, её хотели указать.
        val dated = args.firstOrNull()?.isDigit() == true
        val birthdate = if (dated) parseBirthdate(args.substringBefore(' '), service.today()) else null
        val name = validName(if (dated) args.substringAfter(' ', "") else args)
        val reply = when {
            target == null -> "Отправьте эту команду ответом на сообщение студента."
            target.flag("is_bot") -> "Нужно ответить на сообщение студента, а не бота."
            name == null || dated && birthdate == null ->
                "Нужны фамилия и имя, дата рождения – по желанию: <code>.студент 01.12.2007 Иванов Иван</code>"
            else -> {
                val id = target.long("id")!!
                val added = service.io { saveStudent(chatId, Student(id, name, birthdate ?: students(chatId).firstOrNull { it.userId == id }?.birthdate)) }
                (if (added) "Студент добавлен: " else "Студент обновлён: ") + escape(name)
            }
        }
        service.say(chatId, thread, reply)
    }

    private suspend fun morning(chat: Chat, thread: Long, arg: String) {
        val on = when (arg) {
            "on", "вкл", "да" -> true
            "off", "выкл", "нет" -> false
            else -> null
        }
        val reply = when {
            on == null -> "Включить расписание по утрам – <code>/morning on</code>, выключить – <code>/morning off</code>."
            on && chat.settings.group == null -> "Сначала укажите группу: <code>/setgroup 2бАС1</code>"
            else -> {
                service.io { updateSettings(chat.id) { it.copy(morning = on, morningThreadId = if (on) thread else it.morningThreadId) } }
                if (on) "Буду присылать сюда расписание на день в 7:30. В дни без пар промолчу." else "Больше не присылаю расписание по утрам."
            }
        }
        service.say(chat.id, thread, reply)
    }

    private suspend fun chooseGroup(chatId: Long, thread: Long, query: String, command: String, save: suspend (GroupRef) -> Unit) {
        if (query.isBlank()) {
            service.say(chatId, thread, "Напишите группу после команды: <code>$command 2бАС1</code>")
            return
        }
        val found = runCatching { days.find(query.take(50)) }.getOrNull()
        val reply = when {
            found == null -> "Список групп сейчас не загружается, попробуйте позже."
            found.isEmpty() -> "Группа не найдена, проверьте название."
            found.size > 1 -> "Подходит несколько групп, уточните: " + found.take(MAX_SUGGESTED).joinToString(", ") { escape(it.name) } +
                if (found.size > MAX_SUGGESTED) " и другие" else ""
            else -> {
                save(found[0])
                "Готово, группа – <b>${escape(found[0].name)}</b>. Расписание на завтра: /tomorrow"
            }
        }
        service.say(chatId, thread, reply)
    }

    private suspend fun sendTomorrow(chatId: Long, thread: Long, group: GroupRef?) {
        if (group == null) {
            service.say(chatId, thread, "Сначала укажите группу: <code>/setgroup 2бАС1</code>")
            return
        }
        val today = service.today()
        val day = runCatching { days.day(group, today.plus(1, DateTimeUnit.DAY), today) }.getOrNull()
        if (day == null) service.say(chatId, thread, "Расписание сейчас не загружается, попробуйте позже.")
        else service.sendDay(chatId, thread, day.html, day.startParam)
    }

    /** Отказ показываем там, где писали команду. */
    private suspend fun reporting(chatId: Long, thread: Long, block: suspend () -> Unit) = try {
        block()
    } catch (e: RollcallError) {
        service.say(chatId, thread, "❌ ${e.message}")
        Unit
    }

    suspend fun callback(query: JsonObject) {
        val id = query.str("id") ?: return
        val userId = query.obj("from")?.long("id")
        val chatId = query.obj("message")?.obj("chat")?.long("id")
        val data = query.str("data").orEmpty().split(':')
        val rollcallId = data.getOrNull(1)?.toLongOrNull()
        val answer = Answer.entries.firstOrNull { it.name == data.getOrNull(2) }
        val text = if (data[0] == "rc" && rollcallId != null && answer != null && userId != null && chatId != null) {
            // Молча погасшая кнопка выглядит как принятый ответ, а вебхук Telegram не повторит.
            runCatching { service.answer(rollcallId, chatId, userId, answer) }.getOrElse {
                if (it is CancellationException) throw it
                log.warn("Ответ на перекличку $rollcallId не сохранён: ${it.message}")
                "Не получилось сохранить ответ, нажмите ещё раз"
            }
        } else null
        bot.call("answerCallbackQuery", buildJsonObject {
            put("callback_query_id", id)
            text?.let { put("text", it) }
        })
    }

    /** `my_chat_member` ([own]) – бота добавили, убрали или заблокировали; `chat_member` – сменился админ. */
    suspend fun membership(update: JsonObject, own: Boolean) {
        val chat = update.obj("chat") ?: return
        val chatId = chat.long("id") ?: return
        val now = update.obj("new_chat_member")?.str("status")
        val before = update.obj("old_chat_member")?.str("status")
        when {
            chat.str("type") == "channel" -> return
            chat.str("type") == "private" -> if (own && now == "kicked") service.io { forgetUser(chatId) }
            own && now in GONE -> service.io { leaveChat(chatId, service.now()) }
            own || now in ADMINS || before in ADMINS -> service.refreshChat(chatId, chat.str("title").orEmpty())
        }
    }

    /** Подсказки команд в клиенте Telegram: там допустима только латиница. */
    suspend fun publish() {
        suspend fun set(scope: String, commands: List<Pair<String, String>>) = bot.call("setMyCommands", buildJsonObject {
            putJsonObject("scope") { put("type", scope) }
            putJsonArray("commands") { for ((c, d) in commands) addJsonObject { put("command", c); put("description", d) } }
        })
        set("all_private_chats", listOf(
            "tomorrow" to "Расписание на завтра", "setgroup" to "Выбрать группу",
            "settings" to "Настройки перекличек", "help" to "Помощь",
        ))
        set("all_group_chats", listOf("tomorrow" to "Расписание на завтра", "help" to "Помощь"))
        set("all_chat_administrators", listOf(
            "rollcall" to "Начать перекличку", "rollcallstop" to "Завершить перекличку", "ignore" to "Позвать не ответивших",
            "all" to "Позвать всех", "student" to "Добавить студента (ответом)", "setgroup" to "Группа беседы",
            "morning" to "Расписание по утрам: on или off", "tomorrow" to "Расписание на завтра",
            "settings" to "Настройки и история", "help" to "Помощь",
        ))
    }

    private companion object {
        const val STALE_SECONDS = 600L
        const val MAX_TEXT = 1000
        const val MAX_SUGGESTED = 8
        val GONE = setOf("left", "kicked")
        val ADMINS = setOf("creator", "administrator")
        val ADMIN_COMMANDS = setOf(
            "rollcall", "перекличка", "п", "rollcallstop", "перекличкавсё", "перекличкавсе", "пв", "all", "позвать", "все",
            "ignore", "игнор", "student", "студент", "с", "settings", "настройки", "setgroup", "группа", "morning", "утро",
        )
        const val NO_STUDENTS = "❌ В этой беседе нет студентов, добавьте их командой <code>.студент</code>"
        const val NO_CHATS = "Пока нечего настраивать. Добавьте меня в беседу группы, сделайте админом и напишите там <code>/setgroup 2бАС1</code>. " +
            "Настройки доступны админам беседы."
        val HELP = """
            <b>Для всех</b>
            /tomorrow – расписание на завтра
            /setgroup <code>2бАС1</code> – выбрать группу (в беседе – админам)

            <b>Перекличка, для админов беседы</b>
            .перекличка (.п) <code>текст</code> – начать, текст не обязателен
            .перекличкавсё (.пв) – завершить
            .игнор – позвать тех, кто не ответил
            .позвать (.все) – позвать всех
            .студент (.с) <code>01.12.2007 Иванов Иван</code> – добавить студента, ответом на его сообщение; дата не обязательна
            /morning <code>on</code> – расписание в беседу каждое утро
            /settings – настройки, студенты и история

            Команды с точкой работают, если бот – админ беседы.
        """.trimIndent()
    }
}
