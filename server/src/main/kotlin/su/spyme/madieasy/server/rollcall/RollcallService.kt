package su.spyme.madieasy.server.rollcall

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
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
import org.slf4j.LoggerFactory
import su.spyme.madieasy.data.model.lessonMinutes
import su.spyme.madieasy.server.bot.GroupSchedules
import su.spyme.madieasy.server.bot.TelegramBot.SendResult
import su.spyme.madieasy.server.bot.escape
import su.spyme.madieasy.ui.strings.dayMonth
import su.spyme.madieasy.ui.strings.stringsRu
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration.Companion.days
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

/** Сообщение – до 4000 символов в MAX и 4096 в Telegram; остальное – запас на концовку. */
private const val RESULT_LENGTH = 3800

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
    if (length > RESULT_LENGTH) {
        // Разметка не выходит за строку, поэтому режем по её границе.
        setLength(lastIndexOf("\n", RESULT_LENGTH))
        append("\n…\n\nСписок не поместился, целиком он в приложении: «Переклички», история.")
    }
    if (r.finishedAt != null) append("\n\n✅ Перекличка завершена")
}

/** Повторять незачем: принято или отказано навсегда. */
internal val SendResult.settled: Boolean
    get() = this != SendResult.FAILED && this != SendResult.UNCLEAR

/** Вопрос переклички над кнопками; правки счётчиков повторяют его слово в слово. */
private fun questionText(r: Rollcall): String =
    escape(r.text) + r.endsAt?.let { "\n\n⏳ Перекличка завершится через ${(it - r.startedAt).inWholeMinutes} мин." }.orEmpty()

/** Начало текущего срока хранения истории: 1 августа. */
internal fun historyFrom(today: LocalDate): LocalDate =
    LocalDate(if (today.monthNumber >= 8) today.year else today.year - 1, 8, 1)

/** Отказ, который видит человек – в чате или в приложении. */
class RollcallError(val code: String, message: String) : Exception(message)

/**
 * Переклички в беседах групп: запуск, ответы, напоминания, итог старосте в личку,
 * а также утреннее расписание и дни рождения.
 * Всё состояние в [store], рестарт посреди переклички ничего не теряет.
 */
class RollcallService(
    val store: RollcallStore,
    private val bot: ChatBot,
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

    /** Админ ли [userId] сейчас – по ответу соцсети, а не по сохранённому списку; `null` – она не ответила. */
    suspend fun isAdmin(chatId: Long, userId: Long): Boolean? {
        adminCache[chatId to userId]?.takeIf { it.second > now() }?.let { return it.first }
        return bot.isAdmin(chatId, userId)?.also { adminCache[chatId to userId] = it to now() + ADMIN_TTL }
    }

    /** Перечитывает админов беседы; `null` – соцсеть не ответила, прежний список остаётся. [title] `null` – название узнать. */
    suspend fun refreshChat(chatId: Long, title: String?): Chat? {
        adminCache.keys.removeIf { it.first == chatId }
        val admins = bot.admins(chatId) ?: return null
        val name = title ?: bot.chatTitle(chatId)
        return io { saveChat(chatId, name ?: chat(chatId)?.title.orEmpty(), admins); chat(chatId) }
    }

    /**
     * Беседы, которыми [userId] управляет: бот там есть, человек – админ и хотя бы раз
     * писал боту в личку. Для остальных раздел переклички в приложении не существует.
     */
    suspend fun chatsOf(userId: Long): List<Chat> {
        if (!io { knowsUser(userId) }) return emptyList()
        return io { chatsOfAdmin(userId) }.filter { isAdmin(it.id, userId) ?: throw noAnswer() }
    }

    suspend fun managedChat(userId: Long, chatId: Long): Chat? =
        io { if (knowsUser(userId)) chat(chatId) else null }?.takeIf { isAdmin(chatId, userId) ?: throw noAnswer() }

    // ---- Сообщения ----

    suspend fun say(chatId: Long, threadId: Long, html: String, vararg buttons: ChatButton): Sent = say(chatId, threadId, html, buttons.toList())

    private suspend fun say(chatId: Long, threadId: Long, html: String, buttons: List<ChatButton>): Sent = bot.send(chatId, threadId, html, buttons)

    /** Человеку в личку; не писал боту – не дойдёт. */
    suspend fun tell(userId: Long, html: String): Sent = bot.sendPrivately(userId, html)

    /** Упоминания всех, разложенные по сообщениям: в одно столько, сколько соцсеть примет. */
    suspend fun tags(chatId: Long, people: List<Pair<Long, String>>): List<String> {
        val messages = mutableListOf<String>()
        for (mention in bot.mentions(chatId, people, short = true)) {
            val last = messages.lastOrNull()
            if (last != null && last.length + mention.length + 2 <= TAGS_LENGTH) messages[messages.lastIndex] = "$last, $mention"
            else messages += mention
        }
        return messages
    }

    private fun noAnswer() = RollcallError("messenger_unavailable", "${bot.title} сейчас не отвечает, попробуйте позже")

    /** Сообщение, которое само исчезнет через две минуты. */
    private suspend fun sayBriefly(chatId: Long, threadId: Long, html: String): SendResult {
        val sent = say(chatId, threadId, html)
        sent.messageId?.let { id -> io { deleteLater(chatId, id, now() + BRIEF) } }
        return sent.outcome
    }

    /** false – соцсеть не ответила, стоит повторить. */
    suspend fun delete(chatId: Long, messageId: String?): Boolean = messageId == null || bot.delete(chatId, messageId).settled

    /** Убирает сообщения несостоявшегося запуска. Сначала в очередь: не успеем или не выйдет – удалит [tick]. */
    private suspend fun retract(messages: List<Pair<Long, String>>) {
        for ((chat, message) in messages) guarded("отложенное удаление") { io { deleteLater(chat, message, now()) } }
        for ((chat, message) in messages) if (delete(chat, message)) guarded("отложенное удаление") { io { forgetDeletion(chat, message) } }
    }

    // ---- Перекличка ----

    private fun keyboard(r: Rollcall, settings: ChatSettings, entries: List<Entry>): List<ChatButton> {
        val past = r.lesson?.isPast(r.startedAt) == true
        return Answer.entries.map { a ->
            val label = settings.buttons[a]?.takeIf { it.isNotBlank() } ?: if (past) a.pastButton else a.button
            ChatButton.Press("$label (${entries.count { it.answer == a }})", "rc:${r.id}:${a.name}")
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
            if (!render(r.id).all { it.settled }) renderSoon(r.id)
        }
    }

    /**
     * Запускает перекличку от имени [userId]: итог ему в личку, упоминание всех и сообщение с
     * кнопками в тему [threadId]. [text] `null` – текст из настроек или вопрос о прошедшей паре.
     * Не [confirmed] – права админа соцсеть не подтвердила: вместо итога с именами только отсылка к приложению.
     */
    suspend fun start(chat: Chat, threadId: Long, userId: Long, text: String?, lesson: LessonRef?, confirmed: Boolean = true): Rollcall {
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

        val tagIds = mutableListOf<String>()
        var privateId: String? = null
        var resultId: String? = null
        var messageId: String? = null
        // id пишем после каждой отправки: остановят процесс посреди запуска – их будет чем убрать.
        suspend fun save() = io { setMessages(r.id, messageId, tagIds.joinToString(" ").ifEmpty { null }, resultId) }
        // Сообщения убираем только вслед за записью: без карточки в оставшуюся перекличку не ответить. false – база не ответила.
        suspend fun undo(): Boolean {
            val deleted = guarded("отмена переклички ${r.id}") { io { deleteUnanswered(r.id) } } ?: return false
            if (deleted) retract(listOfNotNull(messageId?.let { chat.id to it }, privateId?.let { userId to it }) + tagIds.map { chat.id to it })
            // Вопрос уже увидели и ответили – перекличка остаётся, её можно завершить как обычно.
            else guarded("сообщения переклички ${r.id}") { save() }
            return true
        }
        try {
            val entries = io { entries(r.id) }
            val result = bot.sendPrivately(userId, if (confirmed) resultText(r, entries) else UNCONFIRMED)
            privateId = result.messageId ?: throw if (!result.outcome.settled) noAnswer()
                else RollcallError("no_private", "Не получилось прислать вам итог. Напишите боту в личку и попробуйте снова")
            if (confirmed) resultId = privateId
            save()
            for (text in tags(chat.id, students.map { it.userId to it.name })) {
                tagIds += say(chat.id, threadId, text).messageId ?: throw SEND_FAILED()
                save()
            }
            messageId = say(chat.id, threadId, questionText(r), keyboard(r, chat.settings, entries)).messageId ?: throw SEND_FAILED()
            save()
        } catch (e: Throwable) {
            // И при отмене: наполовину запущенная перекличка держала бы тему занятой, а сообщения остались бы в беседе.
            val undone = withContext(NonCancellable) { withTimeoutOrNull(CLEANUP_BUDGET) { undo() } }
            if (undone != true) scope.launch {
                for (pause in RENDER_PAUSES) {
                    delay(pause)
                    if (undo()) break
                }
            }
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

    /** Счётчики на кнопках и итог в личке. Группа отвечает разом, поэтому правки копим: у соцсетей лимит на беседу. */
    private fun renderSoon(id: Long) {
        if (!pendingRender.add(id)) return
        scope.launch {
            // Не прошла или ответ потерялся – повторяем: одинаковая правка безвредна. Всё реже и ограниченное число раз.
            for (pause in RENDER_PAUSES) {
                delay(pause)
                pendingRender.remove(id)
                val shown = guarded("перерисовка переклички $id") { render(id).all { it.settled } } == true
                if (shown || !pendingRender.add(id)) return@launch
            }
            pendingRender.remove(id)
        }
    }

    /** Правки одной переклички идут по очереди: зависшая старая иначе перезаписала бы итог. */
    private val renderLocks = ConcurrentHashMap<Long, Mutex>()

    private suspend fun render(id: Long) = renderLocks.getOrPut(id) { Mutex() }.withLock { renderLocked(id) }

    /** Ответы соцсети на правки карточки и итога; пусто – показывать уже негде. */
    private suspend fun renderLocked(id: Long): List<SendResult> {
        val r = io { rollcall(id) } ?: return emptyList()
        val entries = io { entries(id) }
        val card = if (r.finishedAt != null || r.messageId == null) null else io { chat(r.chatId) }?.let { chat ->
            bot.edit(r.chatId, r.messageId, questionText(r), keyboard(r, chat.settings, entries))
        }
        // Админом могли перестать быть посреди переклички: имена и ответы – только при подтверждённых правах.
        // Проверить не вышло – итог остаётся прежним, правку повторим.
        val result = r.resultMessageId?.let {
            when (isAdmin(r.chatId, r.resultChatId)) {
                true -> bot.edit(r.resultChatId, it, resultText(r, entries))
                false -> bot.edit(r.resultChatId, it, REVOKED)
                null -> SendResult.FAILED
            }
        }
        return listOfNotNull(card, result)
    }

    /** false – перекличка уже завершена. */
    suspend fun finish(r: Rollcall): Boolean {
        if (!io { finish(r.id, now()) }) return false
        close(r.id)
        return true
    }

    /**
     * Убирает завершённую перекличку из беседы и показывает итог. Соцсеть не приняла – повторит
     * [tick]; объявление уходит последним и один раз. Сообщения ещё отправляются ([start]) –
     * закроет он сам, когда узнает их id.
     */
    private suspend fun close(id: Long) {
        renderLocks.getOrPut(id) { Mutex() }.withLock {
            val r = io { rollcall(id) } ?: return
            // id вопроса нет у только что начатой; позже его уже не будет, убираем что есть.
            if (r.messageId == null && now() - r.startedAt <= STUCK) return
            val removed = (listOf(r.messageId) + r.tagMessageId?.split(' ').orEmpty()).map { delete(r.chatId, it) }
            val shown = renderLocked(id).all { it.settled }
            if (!shown || !removed.all { it } || !io { markClosed(id) }) return
            val fact = io { entries(id) }.maxByOrNull { it.clicks }?.takeIf { it.clicks > CLICKS_FOR_FUN_FACT }
                ?.let { "\n\nИнтересный факт: ${escape(it.name)} – нажатий на кнопки: ${it.clicks}!" }.orEmpty()
            // Точно не ушло – следующий тик повторит; ответ потерялся – нет, чтобы не объявить дважды.
            if (say(r.chatId, r.threadId, "🙋 Перекличка завершена$fact").outcome == SendResult.FAILED) io { unmarkClosed(id) }
        }
        renderLocks.remove(id)
    }

    /** Упоминает тех, кто не ответил; сообщения сами исчезнут. true – точно ничего не ушло, можно повторить. */
    suspend fun remindSilent(r: Rollcall, minutesLeft: Int? = null): Boolean {
        val silent = io { entries(r.id) }.filter { it.answer == null }
        if (silent.isEmpty()) return false
        val warning = "\n\n⚠ Не забудьте сделать выбор выше, иначе вам проставят отсутствие" +
            minutesLeft?.let { "\n⌛ Осталось минут: $it" }.orEmpty()
        // ponytail: ушла только часть сообщений – не повторяем, иначе часть людей получит напоминание дважды.
        return tags(r.chatId, silent.map { it.userId to it.name })
            .map { sayBriefly(r.chatId, r.threadId, it + warning) }
            .all { it == SendResult.FAILED }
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
            // Строку убираем после ответа соцсети: не ответила – повторим на следующем тике.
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
            // Сообщения ещё отправляются или процесс остановился посреди запуска.
            if (now - r.startedAt <= STUCK || now - upSince < RESTART_GRACE) return
            if (io { deleteUnanswered(r.id) }) {
                retract(
                    listOfNotNull(r.resultMessageId?.let { r.resultChatId to it }) +
                        r.tagMessageId?.split(' ').orEmpty().map { r.chatId to it },
                )
                return
            }
            // Кто-то уже ответил, значит вопрос видели: ведём дальше как обычную.
        }
        // После простоя соцсеть ещё досылает ответы, нажатые вовремя: сразу не завершаем.
        val expired = r.endsAt?.let { now >= it && now - upSince >= RESTART_GRACE } == true
        if (expired || io { entries(r.id) }.none { it.answer == null }) {
            finish(r)
            return
        }
        val endsAt = r.endsAt?.takeIf { it > now } ?: return
        val stage = REMINDERS.firstOrNull { endsAt - now <= it.minutes && it.minutes < endsAt - r.startedAt } ?: return
        if (io { markReminded(r.id, stage) } && remindSilent(r, stage)) io { unmarkReminded(r.id, stage) }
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
            say(chat.id, 0, "🎉 С днём рождения, ${bot.mentions(chat.id, listOf(s.userId to s.name), short = false).single()}! 🎂").outcome
        }
    }

    private suspend fun sendMorning(chat: Chat) {
        val group = chat.settings.group ?: return
        val today = today()
        // Не загрузилось или неизвестно, не праздник ли сегодня, – попробуем на следующем тике.
        val day = days.day(group, today, today)?.takeIf { it.certain } ?: return
        if (day.busy) once(chat.id, "morning", today) { sendDay(chat.id, chat.settings.morningThreadId, day.html, day.startParam) }
    }

    suspend fun sendDay(chatId: Long, threadId: Long, html: String, startParam: String): SendResult =
        bot.sendDay(chatId, threadId, html, startParam)

    /** Отправка один раз в день; точно не ушло – следующий тик повторит, ответ потерялся – нет: пропуск лучше спама. */
    private suspend fun once(chatId: Long, kind: String, day: LocalDate, send: suspend () -> SendResult) {
        if (!io { markSent(chatId, kind, day) }) return
        if (send() == SendResult.FAILED) io { unmarkSent(chatId, kind, day) }
    }

    private companion object {
        val ADMIN_TTL = 5.minutes
        val RESTART_GRACE = 2.minutes
        val CLOSE_RETRY = 1.days
        val MORNING_BUDGET = 3.minutes
        const val MORNING_PARALLEL = 4
        val BRIEF = 2.minutes
        val TICK = 30.seconds
        const val REVOKED = "🙋 Вы больше не админ беседы, поэтому итог переклички здесь не показывается."
        const val UNCONFIRMED = "🙋 Перекличка запущена. Проверить, что вы админ беседы, сейчас не удалось, поэтому итог смотрите в приложении."
        val STUCK = 5.minutes
        /** Перед правкой копим ответы; дальше паузы перед повторами неудавшейся. С ними же повторяем очистку. */
        val RENDER_PAUSES = listOf(2.seconds, 5.seconds, 30.seconds)
        val CLEANUP_BUDGET = 10.seconds
        /** MAX принимает до 4000 символов вместе с разметкой; остальное – запас на текст рядом. */
        const val TAGS_LENGTH = 3600
        val LEFT_CHAT_KEPT = 30.days
        const val CHANGE_DELAY_SECONDS = 60L
        const val CLICKS_FOR_FUN_FACT = 5
        val REMINDERS = listOf(5, 15, 30)
        val BIRTHDAYS_FROM = LocalTime(7, 0)
        val BIRTHDAYS_UNTIL = LocalTime(12, 0)
        val MORNING_FROM = LocalTime(7, 30)
        val MORNING_UNTIL = LocalTime(9, 0)
        val SEND_FAILED = { RollcallError("send_failed", "Не получилось отправить сообщение в беседу") }
    }
}
