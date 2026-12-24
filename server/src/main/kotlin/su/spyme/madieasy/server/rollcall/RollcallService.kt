package su.spyme.madieasy.server.rollcall

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.datetime.Clock
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.daysUntil
import kotlinx.datetime.isoDayNumber
import kotlinx.datetime.minus
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonArray
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.slf4j.LoggerFactory
import su.spyme.madieasy.data.model.lessonMinutes
import su.spyme.madieasy.server.bot.GroupSchedules
import su.spyme.madieasy.server.bot.TelegramBot
import su.spyme.madieasy.server.bot.escape
import su.spyme.madieasy.server.bot.openAppKeyboard
import su.spyme.madieasy.ui.strings.dayMonth
import su.spyme.madieasy.ui.strings.stringsRu
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

internal val MOSCOW = TimeZone.of("Europe/Moscow")

/** Время, за которое пара считается идущей: перекличку часто начинают до звонка. */
private val EARLY = 10.minutes
/** У заочных экзаменов есть только начало («16:00»); длину берём как у обычной пары. */
private const val SINGLE_TIME_MINUTES = 90

/** Начало и конец пары; `null` – время не разобрать. */
internal fun LessonRef.span(): Pair<Instant, Instant>? {
    val (from, to) = lessonMinutes(time)
        ?: runCatching { LocalTime.parse(time.trim().padStart(5, '0')) }.getOrNull()?.let { it.hour * 60 + it.minute }?.let { it to it + SINGLE_TIME_MINUTES }
        ?: return null
    if (from !in 0 until 24 * 60 || to < from) return null
    val start = LocalDateTime(date, LocalTime(from / 60, from % 60)).toInstant(MOSCOW)
    return start to start + (to - from).minutes
}

internal fun LessonRef.isPast(now: Instant): Boolean = span()?.let { now > it.second } ?: false

private val IN_DAY = listOf("в понедельник", "во вторник", "в среду", "в четверг", "в пятницу", "в субботу", "в воскресенье")

/** «Кто был на паре «Физика» в пятницу с 12:20 по 13:50?»; дальше недели назад – ещё и число. */
internal fun pastQuestion(lesson: LessonRef, today: LocalDate): String {
    val day = when (val ago = lesson.date.daysUntil(today)) {
        0 -> "сегодня"
        1 -> "вчера"
        else -> IN_DAY[lesson.date.dayOfWeek.isoDayNumber - 1] + if (ago < 7) "" else ", ${stringsRu().dayMonth(lesson.date)},"
    }
    val time = lesson.time.split("-", "–", "—").map { it.trim() }
    val hours = if (time.size == 2) "с ${time[0]} по ${time[1]}" else "в ${lesson.time.trim()}"
    return "🙋 Кто был на паре «${lesson.subject}» $day $hours?"
}

/** Итог переклички – сообщение старосте в личку. */
internal fun resultText(r: Rollcall, entries: List<Entry>): String = buildString {
    append("🙋 <b>Перекличка</b> · ${r.startedAt.toLocalDateTime(MOSCOW).let { stringsRu().dayMonth(it.date) + ", %02d:%02d".format(it.hour, it.minute) }}")
    r.lesson?.let { append("\n📚 ${escape(it.subject)}, ${stringsRu().dayMonth(it.date)}, ${escape(it.time)}") }
    val here = entries.filter { it.answer == Answer.HERE }
    val away = entries.filter { it.answer == Answer.REASON } + entries.filter { it.answer == Answer.ABSENT }
    val silent = entries.filter { it.answer == null }
    append("\n\n<b>На паре: ${here.size}</b>")
    here.forEach { append("\n${escape(it.name)}") }
    if (away.isNotEmpty()) {
        append("\n\n<b>Не на паре: ${away.size}</b>")
        away.forEach { append("\n${escape(it.name)}${if (it.answer == Answer.REASON) " (по ув. причине)" else ""}") }
    }
    if (silent.isNotEmpty()) {
        append("\n\n<b>Не ответили: ${silent.size}</b>")
        silent.forEach { append("\n${escape(it.name)}") }
    }
    if (r.finishedAt != null) append("\n\n✅ Перекличка завершена")
}

private fun mention(userId: Long, text: String) = "<a href=\"tg://user?id=$userId\">${escape(text)}</a>"

/** Упоминания по первой букве имени: полный список фамилий занял бы пол-экрана. */
internal fun tagAll(people: List<Pair<Long, String>>): String = people.joinToString(", ") { (id, name) ->
    val words = name.split(' ').filter { it.isNotEmpty() }
    mention(id, (words.getOrNull(1) ?: words.firstOrNull() ?: "?").take(1))
}

/** Начало текущего срока хранения истории: 1 августа. */
internal fun historyFrom(today: LocalDate): LocalDate =
    LocalDate(if (today.monthNumber >= 8) today.year else today.year - 1, 8, 1)

/** Отказ, который видит человек – в чате или в приложении. */
class RollcallError(val code: String, message: String) : Exception(message)

/**
 * Переклички в беседах групп: запуск, ответы, напоминания, итог старосте в личку,
 * а также утреннее расписание и дни рождения. Работает только на экземпляре с ботом.
 * Всё состояние в [store], рестарт посреди переклички ничего не теряет.
 */
class RollcallService(
    val store: RollcallStore,
    private val bot: TelegramBot,
    private val days: GroupSchedules,
    private val scope: CoroutineScope,
    private val clock: () -> Instant = { Clock.System.now() },
) {
    private val log = LoggerFactory.getLogger(RollcallService::class.java)

    internal suspend fun <T> io(block: RollcallStore.() -> T): T = withContext(Dispatchers.IO) { store.block() }

    private val upSince = clock()

    fun now(): Instant = clock()
    fun today(): LocalDate = clock().toLocalDateTime(MOSCOW).date

    // ---- Права ----

    private val adminCache = ConcurrentHashMap<Pair<Long, Long>, Pair<Boolean, Instant>>()

    /** Админ ли [userId] сейчас – по ответу Telegram, а не по сохранённому списку; `null` – Telegram не ответил. */
    suspend fun isAdmin(chatId: Long, userId: Long): Boolean? {
        adminCache[chatId to userId]?.takeIf { it.second > now() }?.let { return it.first }
        val member = bot.call("getChatMember", buildJsonObject { put("chat_id", chatId); put("user_id", userId) })
        // Отказ навсегда – беседы или человека в ней нет.
        if (member.result == null) return if (member.outcome.settled) false else null
        val status = ((member.result as? JsonObject)?.get("status") as? JsonPrimitive)?.contentOrNull
        return (status in ADMIN_STATUSES).also { adminCache[chatId to userId] = it to now() + ADMIN_TTL }
    }

    /** Перечитывает админов беседы; `null` – Telegram не ответил, прежний список остаётся. */
    suspend fun refreshChat(chatId: Long, title: String): Chat? {
        adminCache.keys.removeIf { it.first == chatId }
        val admins = (bot.call("getChatAdministrators", buildJsonObject { put("chat_id", chatId) }).result as? JsonArray)
            ?.mapNotNull { (((it as? JsonObject)?.get("user") as? JsonObject)?.get("id") as? JsonPrimitive)?.longOrNull }
            ?: return null
        return io { saveChat(chatId, title, admins); chat(chatId) }
    }

    /**
     * Беседы, которыми [userId] управляет: бот там есть, человек – админ и хотя бы раз
     * писал боту в личку. Для остальных раздел переклички в приложении не существует.
     */
    suspend fun chatsOf(userId: Long): List<Chat> {
        if (!io { knowsUser(userId) }) return emptyList()
        return io { chatsOfAdmin(userId) }.filter { isAdmin(it.id, userId) ?: throw NO_TELEGRAM() }
    }

    suspend fun managedChat(userId: Long, chatId: Long): Chat? =
        io { if (knowsUser(userId)) chat(chatId) else null }?.takeIf { isAdmin(chatId, userId) ?: throw NO_TELEGRAM() }

    // ---- Сообщения ----

    suspend fun say(chatId: Long, threadId: Long, html: String, keyboard: JsonObject? = null): TelegramBot.CallResult =
        bot.call("sendMessage", buildJsonObject {
            put("chat_id", chatId)
            if (threadId != 0L) put("message_thread_id", threadId)
            put("text", html)
            put("parse_mode", "HTML")
            keyboard?.let { put("reply_markup", it) }
        })

    /** Сообщение, которое само исчезнет через две минуты. */
    private suspend fun sayBriefly(chatId: Long, threadId: Long, html: String) {
        say(chatId, threadId, html).messageId?.let { id -> io { deleteLater(chatId, id, now() + BRIEF) } }
    }

    /** false – Telegram не ответил, стоит повторить. */
    suspend fun delete(chatId: Long, messageId: Long?): Boolean = messageId == null ||
        bot.call("deleteMessage", buildJsonObject { put("chat_id", chatId); put("message_id", messageId) }).outcome.settled

    /** Удаляет, а если Telegram не ответил – оставляет это [tick]. */
    private suspend fun discard(chatId: Long, messageId: Long?) {
        if (messageId != null && !delete(chatId, messageId)) guarded("отложенное удаление") { io { deleteLater(chatId, messageId, now()) } }
    }

    /** Повторять незачем: принято или отказано навсегда. */
    private val TelegramBot.SendResult.settled: Boolean
        get() = this != TelegramBot.SendResult.FAILED && this != TelegramBot.SendResult.UNCLEAR

    // ---- Перекличка ----

    private fun keyboard(r: Rollcall, settings: ChatSettings, entries: List<Entry>) = buildJsonObject {
        val past = r.lesson?.isPast(r.startedAt) == true
        putJsonArray("inline_keyboard") {
            for (a in Answer.entries) addJsonArray {
                addJsonObject {
                    val label = settings.buttons[a]?.takeIf { it.isNotBlank() } ?: if (past) a.pastButton else a.button
                    put("text", "$label (${entries.count { it.answer == a }})")
                    put("callback_data", "rc:${r.id}:${a.name}")
                }
            }
        }
    }

    /**
     * Перекличка командой во время пары относится к этой паре. Расписание ищем уже после запуска:
     * МАДИ бывает отвечает по полминуты, ждать его староста на паре не может.
     * Несколько разных пар сразу (подгруппы) – не угадываем.
     */
    fun linkToCurrentLesson(chat: Chat, r: Rollcall) = scope.launch {
        val group = chat.settings.group ?: return@launch
        guarded("пара переклички ${r.id}") {
            val date = r.startedAt.toLocalDateTime(MOSCOW).date
            val lesson = days.day(group, date, date)?.lessons.orEmpty()
                .filter { l -> l.span()?.let { r.startedAt in (it.first - EARLY)..it.second } == true }
                .distinct().singleOrNull() ?: return@guarded
            io { setLesson(r.id, lesson) }
            render(r.id)
        }
    }

    /**
     * Запускает перекличку от имени [userId]: итог ему в личку, упоминание всех и сообщение с
     * кнопками в тему [threadId]. [text] `null` – текст из настроек или вопрос о прошедшей паре.
     */
    suspend fun start(chat: Chat, threadId: Long, userId: Long, text: String?, lesson: LessonRef?): Rollcall {
        val now = now()
        if (lesson != null) {
            val span = lesson.span() ?: throw RollcallError("bad_lesson", "Не разобрать время пары")
            if (now < span.first - EARLY) throw RollcallError("lesson_ahead", "Эта пара ещё не началась")
        }
        val students = io { students(chat.id) }
        if (students.isEmpty()) throw RollcallError("no_students", "В этой беседе нет студентов, добавьте их командой <code>.студент</code>")

        val question = text?.takeIf { it.isNotBlank() }
            ?: lesson?.takeIf { it.isPast(now) }?.let { pastQuestion(it, today()) }
            ?: chat.settings.message
        val endsAt = chat.settings.timer.takeIf { it > 0 }?.let { now + it.minutes }
        val r = io { createRollcall(chat.id, threadId, userId, question, lesson, now, endsAt) }
            ?: throw RollcallError("already_active", "Здесь уже идёт перекличка. Сначала завершите её: <code>.пв</code>")

        var tagId: Long? = null
        var resultId: Long? = null
        var messageId: Long? = null
        try {
            val entries = io { entries(r.id) }
            val result = say(userId, 0, resultText(r, entries))
            resultId = result.messageId ?: throw if (!result.outcome.settled) NO_TELEGRAM()
                else RollcallError("no_private", "Не получилось прислать вам итог. Напишите боту в личку и попробуйте снова")
            tagId = say(chat.id, threadId, tagAll(students.map { it.userId to it.name })).messageId ?: throw SEND_FAILED()
            val note = endsAt?.let { "\n\n⏳ Перекличка завершится через ${chat.settings.timer} мин." }.orEmpty()
            messageId = say(chat.id, threadId, escape(question) + note, keyboard(r, chat.settings, entries)).messageId ?: throw SEND_FAILED()
            io { setMessages(r.id, messageId, tagId, resultId) }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            // Наполовину запущенная перекличка держала бы тему занятой. База не ответила – её уберёт
            // [check], а сообщения убираем в любом случае: их id больше никто не знает.
            guarded("отмена переклички ${r.id}") { io { deleteRollcall(r.id) } }
            discard(chat.id, messageId)
            discard(chat.id, tagId)
            discard(userId, resultId)
            throw e
        }
        // Пока сообщения уходили, перекличку могли завершить, а ответ – нажать: показать это было ещё негде.
        if (io { rollcall(r.id) }?.finishedAt != null) close(r.id) else renderSoon(r.id)
        return r
    }

    suspend fun answer(rollcallId: Long, chatId: Long, userId: Long, answer: Answer): String =
        when (val result = io { answer(rollcallId, chatId, userId, answer, now(), CHANGE_DELAY_SECONDS) }) {
            AnswerResult.Inactive -> "Эта перекличка уже неактивна"
            AnswerResult.NotStudent -> "Вас нет в списке, обратитесь к старосте"
            AnswerResult.Same -> "Вы уже выбрали этот вариант"
            is AnswerResult.Wait -> "Сменить ответ можно раз в минуту, подождите ещё ${result.seconds} сек."
            is AnswerResult.Saved -> {
                renderSoon(rollcallId)
                if (result.changed) "Ответ изменён" else "Спасибо, ответ передан старосте"
            }
        }

    private val pendingRender = ConcurrentHashMap.newKeySet<Long>()

    /** Счётчики на кнопках и итог в личке. Группа отвечает разом, поэтому правки копим: у Telegram лимит на беседу. */
    private fun renderSoon(id: Long) {
        if (!pendingRender.add(id)) return
        scope.launch {
            delay(RENDER_DELAY)
            pendingRender.remove(id)
            runCatching { render(id) }.onFailure { if (it is CancellationException) throw it else log.warn("Перекличка $id не перерисована: ${it.message}") }
        }
    }

    /** Правки одной переклички идут по очереди: зависшая старая иначе перезаписала бы итог. */
    private val renderLocks = ConcurrentHashMap<Long, Mutex>()

    private suspend fun render(id: Long) = renderLocks.getOrPut(id) { Mutex() }.withLock { renderLocked(id) }

    /** true – всё показано или показывать уже негде; false – Telegram не принял, стоит повторить. */
    private suspend fun renderLocked(id: Long): Boolean {
        val r = io { rollcall(id) } ?: return true
        val entries = io { entries(id) }
        if (r.finishedAt == null && r.messageId != null) io { chat(r.chatId) }?.let { chat ->
            bot.call("editMessageReplyMarkup", buildJsonObject {
                put("chat_id", r.chatId)
                put("message_id", r.messageId)
                put("reply_markup", keyboard(r, chat.settings, entries))
            })
        }
        if (r.resultMessageId == null) return true
        return bot.call("editMessageText", buildJsonObject {
            put("chat_id", r.resultChatId)
            put("message_id", r.resultMessageId)
            put("text", resultText(r, entries))
            put("parse_mode", "HTML")
        }).outcome.settled
    }

    /** false – перекличка уже завершена. */
    suspend fun finish(r: Rollcall): Boolean {
        if (!io { finish(r.id, now()) }) return false
        close(r.id)
        return true
    }

    /**
     * Убирает завершённую перекличку из беседы и показывает итог. Telegram не принял – повторит
     * [tick]; объявление уходит последним и один раз. Сообщения ещё отправляются ([start]) –
     * закроет он сам, когда узнает их id.
     */
    private suspend fun close(id: Long) {
        renderLocks.getOrPut(id) { Mutex() }.withLock {
            val r = io { rollcall(id) } ?: return
            if (r.messageId == null) return
            val done = listOf(delete(r.chatId, r.messageId), delete(r.chatId, r.tagMessageId), renderLocked(id)).all { it }
            if (!done || !io { markClosed(id) }) return
            val fact = io { entries(id) }.maxByOrNull { it.clicks }?.takeIf { it.clicks > CLICKS_FOR_FUN_FACT }
                ?.let { "\n\nИнтересный факт: ${escape(it.name)} – нажатий на кнопки: ${it.clicks}!" }.orEmpty()
            say(r.chatId, r.threadId, "🙋 Перекличка завершена$fact")
        }
        renderLocks.remove(id)
    }

    /** Упоминает тех, кто не ответил; сообщение само исчезнет. */
    suspend fun remindSilent(r: Rollcall, minutesLeft: Int? = null) {
        val silent = io { entries(r.id) }.filter { it.answer == null }
        if (silent.isEmpty()) return
        sayBriefly(
            r.chatId, r.threadId,
            tagAll(silent.map { it.userId to it.name }) + "\n\n⚠ Не забудьте сделать выбор выше, иначе вам проставят отсутствие" +
                minutesLeft?.let { "\n⌛ Осталось минут: $it" }.orEmpty(),
        )
    }

    // ---- По расписанию ----

    fun startTicking() {
        fun every(block: suspend () -> Unit) = scope.launch {
            while (isActive) {
                guarded("тик") { block() }
                delay(TICK)
            }
        }
        every { tick() }
        // Отдельно: утреннее расписание ждёт МАДИ, а напоминания и завершение ждать не должны.
        every { tickMorning() }
    }

    internal suspend fun tick() {
        val now = now()
        guarded("удаление сообщений") { 
            // Строку убираем после ответа Telegram: не ответил – повторим на следующем тике.
            for ((chat, message) in io { dueDeletions(now) }) if (delete(chat, message)) io { forgetDeletion(chat, message) }
        }
        for (r in guarded("список перекличек") { io { activeRollcalls() } }.orEmpty()) guarded("перекличка ${r.id}") { check(r, now) }
        for (id in guarded("список завершённых") { io { unclosedRollcalls(since = now - CLOSE_RETRY) } }.orEmpty()) guarded("завершение $id") { close(id) }
        val time = now.toLocalDateTime(MOSCOW).time
        if (time in BIRTHDAYS_FROM..BIRTHDAYS_UNTIL) for (chat in io { chats() }) guarded("дни рождения ${chat.id}") {
            if (chat.settings.birthdays) congratulate(chat)
        }
        if (time.minute == 0) guarded("сроки хранения") {
            io { cleanup(historyFrom(today()).atStartOfDayIn(MOSCOW), now - LEFT_CHAT_KEPT, today().minus(7, DateTimeUnit.DAY)) }
        }
    }

    internal suspend fun tickMorning() {
        if (now().toLocalDateTime(MOSCOW).time !in MORNING_FROM..MORNING_UNTIL) return
        val waiting = io { chats().filter { it.settings.morning && !wasSent(it.id, "morning", today()) } }
        for (part in waiting.chunked(MORNING_PARALLEL)) coroutineScope {
            for (chat in part) launch { guarded("утро ${chat.id}") { withTimeoutOrNull(MORNING_BUDGET) { sendMorning(chat) } } }
        }
    }

    /** Сбой в одной беседе не должен останавливать остальные. */
    private suspend fun <T> guarded(what: String, block: suspend () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        log.warn("Не выполнено, $what: ${e.message}")
        null
    }

    private suspend fun check(r: Rollcall, now: Instant) {
        if (r.messageId == null) {
            // Процесс упал между записью и отправкой: такую перекличку в беседе никто не видел.
            if (now - r.startedAt > STUCK) io { deleteRollcall(r.id) }
            return
        }
        // После простоя Telegram ещё досылает ответы, нажатые вовремя: сразу не завершаем.
        val expired = r.endsAt?.let { now >= it && now - upSince >= RESTART_GRACE } == true
        if (expired || io { entries(r.id) }.none { it.answer == null }) {
            finish(r)
            return
        }
        val endsAt = r.endsAt?.takeIf { it > now } ?: return
        val stage = REMINDERS.firstOrNull { endsAt - now <= it.minutes && it.minutes < endsAt - r.startedAt } ?: return
        if (io { markReminded(r.id, stage) }) remindSilent(r, stage)
    }

    private suspend fun congratulate(chat: Chat) {
        val today = today()
        val leap = today.year % 4 == 0 && (today.year % 100 != 0 || today.year % 400 == 0)
        val born = io { students(chat.id) }.filter { s ->
            val b = s.birthdate ?: return@filter false
            // Родившихся 29 февраля в обычный год поздравляем 28-го.
            b.monthNumber == today.monthNumber && (b.dayOfMonth == today.dayOfMonth ||
                !leap && b.monthNumber == 2 && b.dayOfMonth == 29 && today.dayOfMonth == 28)
        }
        for (s in born) once(chat.id, "birthday:${s.userId}", today) {
            say(chat.id, 0, "🎉 С днём рождения, ${mention(s.userId, s.name)}! 🎂").outcome
        }
    }

    private suspend fun sendMorning(chat: Chat) {
        val group = chat.settings.group ?: return
        val today = today()
        // Не загрузилось или неизвестно, не праздник ли сегодня, – попробуем на следующем тике.
        val day = days.day(group, today, today)?.takeIf { it.certain } ?: return
        if (day.busy) once(chat.id, "morning", today) { sendDay(chat.id, chat.settings.morningThreadId, day.html, day.startParam) }
    }

    suspend fun sendDay(chatId: Long, threadId: Long, html: String, startParam: String): TelegramBot.SendResult =
        bot.call("sendRichMessage", buildJsonObject {
            put("chat_id", chatId)
            if (threadId != 0L) put("message_thread_id", threadId)
            putJsonObject("rich_message") {
                put("html", html)
                put("skip_entity_detection", true)
            }
            put("reply_markup", openAppKeyboard(bot, startParam))
        }).outcome

    /** Отправка один раз в день; точно не ушло – следующий тик повторит, ответ потерялся – нет: пропуск лучше спама. */
    private suspend fun once(chatId: Long, kind: String, day: LocalDate, send: suspend () -> TelegramBot.SendResult) {
        if (!io { markSent(chatId, kind, day) }) return
        if (send() == TelegramBot.SendResult.FAILED) io { unmarkSent(chatId, kind, day) }
    }

    private companion object {
        val ADMIN_STATUSES = setOf("creator", "administrator")
        val ADMIN_TTL = 5.minutes
        val RESTART_GRACE = 2.minutes
        val CLOSE_RETRY = 1.hours
        val MORNING_BUDGET = 3.minutes
        const val MORNING_PARALLEL = 4
        val BRIEF = 2.minutes
        val TICK = 30.seconds
        val STUCK = 5.minutes
        val RENDER_DELAY = 2.seconds
        val LEFT_CHAT_KEPT = 30.days
        const val CHANGE_DELAY_SECONDS = 60L
        const val CLICKS_FOR_FUN_FACT = 5
        val REMINDERS = listOf(5, 15, 30)
        val BIRTHDAYS_FROM = LocalTime(7, 0)
        val BIRTHDAYS_UNTIL = LocalTime(12, 0)
        val MORNING_FROM = LocalTime(7, 30)
        val MORNING_UNTIL = LocalTime(9, 0)
        val NO_TELEGRAM = { RollcallError("telegram_unavailable", "Telegram сейчас не отвечает, попробуйте позже") }
        val SEND_FAILED = { RollcallError("send_failed", "Не получилось отправить сообщение в беседу") }
    }
}
