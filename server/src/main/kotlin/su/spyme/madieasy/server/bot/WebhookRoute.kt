package su.spyme.madieasy.server.bot

import io.ktor.http.HttpStatusCode
import io.ktor.server.request.receiveText
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.post
import io.micrometer.core.instrument.MeterRegistry
import io.micrometer.core.instrument.Timer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.datetime.Clock
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.isoDayNumber
import kotlinx.datetime.minus
import kotlinx.datetime.plus
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArrayBuilder
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import net.logstash.logback.marker.Markers
import org.slf4j.LoggerFactory
import su.spyme.madieasy.data.model.AcademicCalendar
import su.spyme.madieasy.data.model.DayStatus
import su.spyme.madieasy.data.model.DayStatusResolver
import su.spyme.madieasy.data.model.ExamScheduleState
import su.spyme.madieasy.data.model.Frequency
import su.spyme.madieasy.data.model.Group
import su.spyme.madieasy.data.model.LessonType
import su.spyme.madieasy.data.model.WeekSchedule
import su.spyme.madieasy.data.model.WeekType
import su.spyme.madieasy.data.model.ZaochLesson
import su.spyme.madieasy.data.model.allDayOn
import su.spyme.madieasy.data.model.lessonsOn
import su.spyme.madieasy.data.model.weekTypeForDate
import su.spyme.madieasy.server.ServerConfig
import su.spyme.madieasy.ui.strings.dayMonth
import su.spyme.madieasy.ui.strings.stringsRu
import su.spyme.madieasy.server.rollcall.BotCommands
import su.spyme.madieasy.server.rollcall.telegramCallback
import su.spyme.madieasy.server.rollcall.telegramMembership
import su.spyme.madieasy.server.rollcall.telegramMessage
import su.spyme.madieasy.server.service.MadiService
import su.spyme.madieasy.server.webapp.ZaochPages
import su.spyme.madieasy.server.webapp.zaochStartParam
import java.security.MessageDigest
import java.util.Base64
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

private val log = LoggerFactory.getLogger("WebhookRoute")
private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }
internal val MOSCOW_TZ = TimeZone.of("Europe/Moscow")

// Слова, по которым в inline-режиме показываем не группы, а промо-карточку.
// На карточке кнопки на каждую поверхность (Telegram-приложение, RuStore),
// чтобы любой мог быстро поделиться ботом, не вводя ссылки руками.
private val PROMO_TRIGGERS = setOf("реклама", "promo", "share", "поделиться")
private const val PROMO_RESULT_ID = "promo-v5"
private const val RUSTORE_URL = "https://www.rustore.ru/catalog/app/su.spyme.madieasy"
// Лендинг лежит в webapp/promo и отдаётся той же статикой, что и приложение.
private const val LANDING_URL = "https://madieasy.ru/promo/"

/** На очную группу делаем до 2 карточек (сегодня + завтра); лимит Telegram – 50 результатов. */
private const val MAX_INLINE_GROUPS = 8

/** `/start setgroup` – сюда ведёт кнопка inline-ответа, когда группа человека неизвестна. */
internal const val START_SET_GROUP = "setgroup"

/** Короче – ещё не вопрос, а начало слова. */
private const val MIN_QUESTION = 3

// Те же типы, что бот запрашивает в allowed_updates при setWebhook.
private val UPDATE_TYPES = listOf("message", "inline_query", "chosen_inline_result", "callback_query", "my_chat_member", "chat_member")

// Бот пишет только по-русски.
private val RU = stringsRu()

fun Route.botRoutes(
    config: ServerConfig,
    bot: TelegramBot,
    service: MadiService,
    registry: MeterRegistry,
    zaoch: () -> ZaochPages = { ZaochPages(emptyMap(), Instant.DISTANT_PAST) },
    commands: BotCommands? = null,
    assistant: AssistantChat? = null,
) {
    val promoMedia = PromoMedia(
        bot = bot,
        shotsDir = java.io.File(config.webappDir, "promo/shots"),
        cacheFile = config.stateDir?.let { java.io.File(it, "promo-media.json") },
        uploadChatId = config.adminChatId,
    )
    post(config.webhookPath) {
        // Секрет сверяется до чтения тела: чужой запрос не разбирается и ничего не запускает.
        val secret = call.request.headers["X-Telegram-Bot-Api-Secret-Token"].orEmpty()
        if (!MessageDigest.isEqual(secret.toByteArray(), bot.webhookSecret.toByteArray())) {
            registry.counter("bot_updates_rejected_total").increment()
            call.respond(HttpStatusCode.Forbidden)
            return@post
        }
        val raw = call.receiveText()
        call.respond(HttpStatusCode.OK)

        call.application.launch {
            runCatching {
                val update = json.parseToJsonElement(raw).jsonObject
                handleUpdate(update, bot, service, registry, promoMedia, zaoch, call.application, commands, assistant)
            }.onFailure {
                log.warn("Хэндлер update'а упал: ${it.message}", it)
            }
        }
    }
}

private suspend fun handleUpdate(
    update: JsonObject,
    bot: TelegramBot,
    service: MadiService,
    registry: MeterRegistry,
    promoMedia: PromoMedia,
    zaoch: () -> ZaochPages,
    background: CoroutineScope,
    commands: BotCommands?,
    assistant: AssistantChat?,
) {
    val type = UPDATE_TYPES.firstOrNull { update[it] != null } ?: "unknown"
    registry.counter("bot_updates_total", "type", type).increment()

    val payload = update[type]?.jsonObject ?: return
    timed(registry, type) {
        when (type) {
            "message" -> {
                // Вопрос в беседе – раньше команд: они забирают всё, что написано в беседах.
                // Переход за ответом – после них: они запоминают каждого, кто написал в личку. Но и после «наше»:
                // так они отвечают на всё давнее, а здесь надо хотя бы попросить спросить ещё раз.
                val done = assistant?.inGroup(payload) == true ||
                    (commands?.telegramMessage(payload) == true) or (assistant?.start(payload) == true) || handleMessage(payload, bot)
                if (!done) assistant?.inPrivate(payload)
            }
            "callback_query" -> if (assistant?.callback(payload) != true) commands?.telegramCallback(payload, bot)
            "my_chat_member" -> commands?.telegramMembership(payload, own = true)
            "chat_member" -> commands?.telegramMembership(payload, own = false)
            "inline_query" -> handleInlineQuery(payload, bot, service, registry, promoMedia, zaoch, background, assistant)
            "chosen_inline_result" -> if (assistant?.chosen(payload) != true) handleChosenInlineResult(payload, service)
        }
    }
}

private inline fun timed(
    registry: MeterRegistry,
    handler: String,
    block: () -> Unit,
) {
    val sample = Timer.start(registry)
    var outcome = "ok"
    try {
        block()
    } catch (e: Throwable) {
        outcome = "error"
        throw e
    } finally {
        sample.stop(registry.timer("bot_handler_seconds", "handler", handler, "outcome", outcome))
    }
}

/** false – это не `/start`. */
private suspend fun handleMessage(message: JsonObject, bot: TelegramBot): Boolean {
    val chat = message["chat"]?.jsonObject ?: return false
    val chatId = (chat["id"] as? JsonPrimitive)?.content?.toLongOrNull() ?: return false
    val text = (message["text"] as? JsonPrimitive)?.content ?: return false

    if (!text.startsWith("/start")) return false
    if (text.substringAfter(' ', "") == START_SET_GROUP) {
        bot.sendMessage(chatId, "Напишите свою группу после команды: <code>/setgroup 2бАС1</code>")
    } else {
        // Пишем chat.id в лог — админу удобно сходить в docker logs и
        // вытащить свой ADMIN_CHAT_ID.
        val username = (chat["username"] as? JsonPrimitive)?.content
        log.info("/start от chat.id=$chatId username=${username ?: "<нет>"}")
        val replyMarkup = buildJsonObject {
            put("inline_keyboard", buildJsonArray {
                add(buildJsonArray {
                    add(buildJsonObject {
                        put("text", JsonPrimitive("Открыть расписание"))
                        put("web_app", buildJsonObject { put("url", JsonPrimitive(bot.webappUrl)) })
                    })
                })
            })
        }
        bot.sendMessage(
            chatId,
            "Привет! Я бот <b>MadiEasy</b> — открой WebApp кнопкой ниже, чтобы увидеть своё расписание.\n\n" +
                "Или просто спроси здесь: <i>что завтра</i>, <i>где физика</i>, <i>до скольки сегодня</i>. " +
                "Группу запомню после команды <code>/setgroup 2бАС1</code>.\n\n" +
                "В любом чате введи <code>@${bot.username} во сколько завтра пары</code> – отвечу прямо там. " +
                "А по <code>@${bot.username} группа</code> найду расписание и пришлю на сегодня или завтра. " +
                "Нужен другой день – допиши дату: <code>@${bot.username} группа 24.10</code>.",
            replyMarkup,
        )
    }
    return true
}

private suspend fun handleInlineQuery(
    query: JsonObject,
    bot: TelegramBot,
    service: MadiService,
    registry: MeterRegistry,
    promoMedia: PromoMedia,
    zaoch: () -> ZaochPages,
    background: CoroutineScope,
    assistant: AssistantChat?,
) {
    val queryId = (query["id"] as? JsonPrimitive)?.content ?: return
    val q = (query["query"] as? JsonPrimitive)?.content.orEmpty().trim()

    // Считаем «форму» запроса: длину и состав символов — содержит ли
    // цифры (скорее всего ищут номер группы), только буквы (скорее всего
    // ищут по факультету/кафедре) или смешанное. Сам текст никуда не
    // пишем — чтобы поисковые истории пользователей не утекали в метрики.
    registry.summary("bot_inline_query_length").record(q.length.toDouble())
    val shape = when {
        q.isEmpty() -> "empty"
        q.any { it.isDigit() } && q.any { it.isLetter() } -> "mixed"
        q.any { it.isDigit() } -> "numeric"
        q.any { it.isLetter() } -> "alpha"
        else -> "other"
    }
    registry.counter("bot_inline_query_shape_total", "shape", shape).increment()

    if (PROMO_TRIGGERS.any { q.equals(it, ignoreCase = true) }) {
        // Карточка со скриншотами — rich-сообщение; не вышло (нет file_id,
        // Telegram не принял) — та же карточка текстом.
        val shots = promoMedia.fileIds()
        val rich = shots != null &&
            bot.answerInlineQuery(queryId, buildJsonArray { addPromoRichArticle(bot, shots) }, cacheTimeSec = 60)
        if (!rich) bot.answerInlineQuery(queryId, buildJsonArray { addPromoArticle(bot) }, cacheTimeSec = 60)
        registry.counter("bot_inline_query_results_total", "outcome", if (rich) "promo_rich" else "promo").increment()
        return
    }

    val today = Clock.System.now().toLocalDateTime(MOSCOW_TZ).date
    // «1бИТСн3 24.10» — расписание на дату, просто «1бИТСн3» — на сегодня и завтра.
    val (name, date) = parseInlineQuery(q, today)

    // «зав» – расписание своей группы. Ответ личный, групповые карточки идут после него. Долго ждать его
    // нельзя, запрос протухнет: не успел – догрузится в фоне и прогреет кэш к следующему нажатию.
    val started = TimeSource.Monotonic.markNow()
    val userId = (query["from"] as? JsonObject)?.get("id")?.let { (it as? JsonPrimitive)?.content?.toLongOrNull() }
    val groups = runCatching { service.getGroups() }.getOrDefault(emptyList())
    val (matches, extramural) = findGroups(name, groups, zaoch, MAX_INLINE_GROUPS)
    // Группу с номером уже нашли – это точно не вопрос.
    val own = assistant?.takeIf { userId != null && q.isNotEmpty() && ((matches.isEmpty() && extramural.isEmpty()) || name.none(Char::isDigit)) }
        ?.let { background.async { it.ownGroup(userId!!) } }
    val pending = own?.let { background.async { runCatching { assistant.inline(q, it.await()) }.getOrNull() } }
    val days = if (date != null) listOf(date to "d$date") else listOf(today to "today", today.plus(1, DateTimeUnit.DAY) to "tomorrow")
    val loaded = loadGroupDays(matches, days.map { it.first }, service, background)
    // Карточки грузились одновременно с ответом, поэтому срок у них общий.
    val answer = withTimeoutOrNull(maxOf(SESSION_INFO_BUDGET - started.elapsedNow(), 1.milliseconds)) { pending?.await() }
    if (answer != null && matches.isEmpty() && extramural.isEmpty()) {
        registry.counter("bot_inline_query_results_total", "outcome", "assistant").increment()
        bot.answerInlineQuery(queryId, buildJsonArray { answer.article?.let { add(it) } }, cacheTimeSec = 10, personal = true, button = answer.button)
        return
    }

    // Не группа и не готовый ответ – предлагаем спросить. «2бас9» – опечатка в группе, а не вопрос.
    if (assistant != null && userId != null && matches.isEmpty() && extramural.isEmpty() && name.length >= MIN_QUESTION && (name.none(Char::isDigit) || ' ' in name)) {
        registry.counter("bot_inline_query_results_total", "outcome", "ask").increment()
        // Группа не успела прочитаться – узнаем её, когда карточку отправят.
        val group = own?.takeIf { it.isCompleted }?.await()?.getOrNull()
        bot.answerInlineQuery(queryId, buildJsonArray { add(assistant.askCard(q, userId, group)) }, cacheTimeSec = 10, personal = true)
        return
    }

    if (matches.isEmpty() && extramural.isEmpty()) {
        registry.counter("bot_inline_query_results_total", "outcome", "no_match").increment()
        bot.answerInlineQuery(queryId, buildJsonArray { /* пусто */ }, cacheTimeSec = 5)
        return
    }
    registry.counter("bot_inline_query_results_total", "outcome", "match").increment()
    registry.summary("bot_inline_query_matches").record((matches.size + extramural.size).toDouble())

    // Здесь `inline_match` НЕ пишем. Каждое нажатие клавиши — это новый
    // inline_query, и если логировать здесь, любая «промежуточная»
    // группа из подсказок раздувалась бы так, будто её реально выбрали.
    // Реальный сигнал «пользователь выбрал группу» приходит отдельно —
    // в chosen_inline_result, см. ниже.

    val weekType = service.weekTypeOrFallback()
    // Для даты через месяц чередование недель от сегодняшней ошибается на переносах — берём календарь МАДИ.
    val weekCalendar = if (matches.isEmpty()) emptyList() else runCatching { service.getWeekCalendar() }.getOrDefault(emptyList())

    val results = buildJsonArray {
        answer?.article?.let { add(it) }
        matches.zip(loaded).forEach { (group, d) ->
            for (c in fullTimeCards(days, date != null, today, d.calendar, d.exams)) addScheduleArticle(
                group, c.date, weekTypeForDate(today, c.date, weekType, weekCalendar), d.schedule, c.kind, bot, c.status, d.exams,
            )
        }
        extramural.forEach { (groupName, lessons) -> addZaochArticle(groupName, lessons, today, date, bot) }
    }
    bot.answerInlineQuery(queryId, results, cacheTimeSec = if (answer != null) 10 else 30, personal = answer != null, button = answer?.button)
}

/** Очные ([groups]) и заочные группы, в имени которых есть [name]; вместе не больше [limit]. */
internal fun findGroups(
    name: String,
    groups: List<Group>,
    zaoch: () -> ZaochPages,
    limit: Int,
): Pair<List<Group>, List<Map.Entry<String, List<ZaochLesson>>>> {
    if (name.isBlank()) return emptyList<Group>() to emptyList()
    val matches = groups.filter { it.name.contains(name, ignoreCase = true) }.take(limit)
    // Заочных групп у МАДИ в списке нет — они из статики скрапера, как на страницах /groups.
    val extramural = runCatching { zaoch().groups }.getOrDefault(emptyMap())
        .filterKeys { it.contains(name, ignoreCase = true) }
        .toSortedMap().entries.take(limit - matches.size)
    return matches to extramural
}

internal data class DayCard(val date: LocalDate, val kind: String, val status: DayStatus)

/**
 * Карточки очной группы: [days] с типом дня из графика. Идёт сессия, а
 * дата в запросе не указана ([dated]) — вместо них одна, как у заочников:
 * ближайший день с экзаменом. Экзаменов МАДИ ещё не выложил — карточка
 * сессии с объяснением; все экзамены прошли — обычные дни.
 */
internal fun fullTimeCards(
    days: List<Pair<LocalDate, String>>,
    dated: Boolean,
    today: LocalDate,
    calendar: AcademicCalendar?,
    exams: ExamScheduleState?,
): List<DayCard> {
    val status = { day: LocalDate -> DayStatusResolver.resolve(day, calendar) }
    val sessionDay = if (dated) null else days.map { it.first }.firstOrNull { status(it) == DayStatus.ExamSession }
    val nextExam = (exams as? ExamScheduleState.Ready)?.exams?.filter { it.date >= today }?.minByOrNull { it.dateTime }
    return when {
        sessionDay != null && nextExam != null -> listOf(DayCard(nextExam.date, "exam", DayStatus.ExamSession))
        sessionDay != null && exams !is ExamScheduleState.Ready -> listOf(DayCard(sessionDay, "session", DayStatus.ExamSession))
        else -> days.map { (day, kind) -> DayCard(day, kind, status(day)) }
    }
}

/** Пары, график учебного процесса и — если нужны — экзамены очной группы. */
internal class GroupDays(val schedule: WeekSchedule?, val calendar: AcademicCalendar?, val exams: ExamScheduleState?)

/** Сколько inline-запрос ждёт график и экзамены, прежде чем ответить без них. */
private val SESSION_INFO_BUDGET = 3.seconds

/**
 * Грузит для групп пары, график и экзамены — параллельно. График и
 * экзамены ждём не дольше [SESSION_INFO_BUDGET]: на холодном кэше подбор
 * графика — несколько запросов к МАДИ. Не дождались — карточка покажет
 * обычную неделю, а загрузка доработает в [background] и прогреет кэш к
 * следующему запросу. Экзамены нужны, только если среди [days] есть сессия.
 */
internal suspend fun loadGroupDays(
    groups: List<Group>,
    days: List<LocalDate>,
    service: MadiService,
    background: CoroutineScope,
): List<GroupDays> = coroutineScope {
    val started = TimeSource.Monotonic.markNow()
    suspend fun <T> inBudget(d: Deferred<T>): T? = withTimeoutOrNull(SESSION_INFO_BUDGET - started.elapsedNow()) { d.await() }
    groups.map { group ->
        val schedule = async { runCatching { service.getSchedule(group) }.getOrNull() }
        val calendar = background.async { runCatching { service.getGroupCalendar(group.name) }.getOrNull() }
        async {
            val cal = inBudget(calendar)
            val exams = if (days.none { DayStatusResolver.resolve(it, cal) == DayStatus.ExamSession }) null
            else inBudget(background.async { runCatching { service.getExamSchedule(group) }.getOrNull() })
            GroupDays(schedule.await(), cal, exams)
        }
    }.awaitAll()
}

/**
 * Telegram присылает `chosen_inline_result` только когда пользователь
 * реально тапнул одну из подсказок. Именно это нам и нужно — «группа
 * выбрана через inline-режим», а не «группа появилась в подсказке во
 * время набора», что отражает `inline_query`.
 *
 * `result_id` мы кладём на каждую карточку как `"${group.id}-today"`
 * или `"${group.id}-tomorrow"` (см. [addScheduleArticle]). Здесь
 * вытаскиваем число до `-` и находим группу в том же кэше, что и в
 * inline_query. Чтобы это вообще работало, у бота должен быть включён
 * inline feedback (BotFather → /setinlinefeedback) И тип
 * `chosen_inline_result` должен лежать в `allowed_updates` при
 * setWebhook.
 */
private suspend fun handleChosenInlineResult(
    chosen: JsonObject,
    service: MadiService,
) {
    val resultId = (chosen["result_id"] as? JsonPrimitive)?.content ?: return
    // Заочная карточка: id несёт само имя группы (см. [addZaochArticle]),
    // поля — как у событий webapp для заочника: имя и extramural, без groupId.
    val group = zaochNameFromResultId(resultId)?.let { mapOf("groupName" to it, "extramural" to "true") } ?: run {
        val groupId = resultId.substringBefore('-').toIntOrNull() ?: return
        val group = runCatching { service.getGroups() }.getOrDefault(emptyList())
            .firstOrNull { it.id == groupId } ?: return
        mapOf("groupId" to group.id.toString(), "groupName" to group.name)
    }

    val fields = mapOf("name" to "inline_match", "app" to "bot") + group + ("kind" to "event")
    LoggerFactory.getLogger("AppEvents").info(Markers.appendEntries(fields), "inline_match")
}

// ---- Сборка результатов для inline-режима ----

private fun JsonArrayBuilder.addScheduleArticle(
    group: Group,
    date: LocalDate,
    weekType: WeekType,
    schedule: WeekSchedule?,
    kind: String,
    bot: TelegramBot,
    status: DayStatus,
    exams: ExamScheduleState?,
) {
    val title = when (kind) {
        "today" -> "Расписание сегодня"
        "tomorrow" -> "Расписание завтра"
        "exam" -> "Ближайший экзамен"
        "session" -> RU.dayStatusExamSession
        else -> "Расписание на ${RU.dayMonth(date)}"
    } + " — ${group.name}"
    val dayName = RU.daysShort[date.dayOfWeek.isoDayNumber - 1].lowercase()
    val dateText = "${RU.dayMonth(date)}, $dayName"
    val body = formatScheduleMessage(group, date, weekType, schedule, status, exams)

    add(buildJsonObject {
        put("type", JsonPrimitive("article"))
        put("id", JsonPrimitive("${group.id}-$kind"))
        put("title", JsonPrimitive(title))
        put("description", JsonPrimitive(dateText))
        put("input_message_content", buildJsonObject {
            // Rich-сообщение: заголовок, разделитель и карточка-цитата на
            // каждую пару вместо сплошного текста. Автоопределение сущностей
            // выключено — иначе номера аудиторий и групп Телеграм подсвечивает
            // как телефоны и хэштеги.
            put("rich_message", buildJsonObject {
                put("html", JsonPrimitive(body))
                put("skip_entity_detection", JsonPrimitive(true))
            })
        })
        put("reply_markup", openAppKeyboard(bot, datedStartParam(date, "group-${group.id}")))
    })
}

/**
 * Карточка заочной группы. Занятия у заочников идут редкими блоками,
 * поэтому вместо «сегодня/завтра» — ближайший день с парами, а если
 * в запросе была [date] — она.
 * id — `zgroup-<base64 имени>:next` (или `:d<дата>`): по нему [handleChosenInlineResult]
 * узнаёт группу без поиска. Имена короткие, в 64 байта id влезают.
 */
private fun JsonArrayBuilder.addZaochArticle(
    name: String,
    lessons: List<ZaochLesson>,
    today: LocalDate,
    date: LocalDate?,
    bot: TelegramBot,
) {
    val shown = date ?: lessons.filter { it.date >= today }.minOfOrNull { it.date }
    add(buildJsonObject {
        put("type", JsonPrimitive("article"))
        put("id", JsonPrimitive("${zaochStartParam(name)}:${date?.let { "d$it" } ?: "next"}"))
        put("title", JsonPrimitive(if (date != null) "Расписание на ${RU.dayMonth(date)} — $name" else "Ближайшие занятия — $name"))
        put("description", JsonPrimitive(shown?.let { "${RU.dayMonth(it)}, ${RU.daysShort[it.dayOfWeek.isoDayNumber - 1].lowercase()}" } ?: "В этом семестре занятий больше нет"))
        put("input_message_content", buildJsonObject {
            put("rich_message", buildJsonObject {
                put("html", JsonPrimitive(formatZaochMessage(name, shown, lessons)))
                put("skip_entity_detection", JsonPrimitive(true))
            })
        })
        put("reply_markup", openAppKeyboard(bot, datedStartParam(shown, zaochStartParam(name))))
    })
}

/** Имя заочной группы из id её карточки, `null` — карточка очной. */
internal fun zaochNameFromResultId(resultId: String): String? {
    if (!resultId.startsWith(ZGROUP_PREFIX)) return null
    val b64 = resultId.removePrefix(ZGROUP_PREFIX).substringBefore(':')
    return runCatching { String(Base64.getUrlDecoder().decode(b64)) }.getOrNull()
}

private const val ZGROUP_PREFIX = "zgroup-"

// ---- Дата в конце inline-запроса ----

/** Inline-запрос, разобранный на группу и дату в его конце; [date] `null` — даты не было. */
internal data class InlineQuery(val group: String, val date: LocalDate?)

// «24.10», «24/10/26», «24.10.2026».
private val NUMERIC_DATE = Regex("""(?:^|\s)(\d{1,2})[./](\d{1,2})(?:[./](\d{4}|\d{2}))?$""")
// «24 октября», «24 окт.», «24 октябрь».
private val WORD_DATE = Regex("""(?:^|\s)(\d{1,2})\s+(\p{L}{3,})\.?$""")
// «мар» раньше «ма», иначе март станет маем.
private val MONTH_STEMS = listOf("янв", "фев", "мар", "апр", "ма", "июн", "июл", "авг", "сен", "окт", "ноя", "дек")
private val RELATIVE_DAYS = mapOf("сегодня" to 0, "завтра" to 1, "послезавтра" to 2)
private val WEEKDAYS = listOf(
    setOf("пн", "понедельник"), setOf("вт", "вторник"), setOf("ср", "среда", "среду"), setOf("чт", "четверг"),
    setOf("пт", "пятница", "пятницу"), setOf("сб", "суббота", "субботу"), setOf("вс", "воскресенье"),
)
// «1бИТСн3 на 24.10», «1бИТСн3 в пятницу».
private val PREPOSITION = Regex("""(?:^|\s+)(?:на|в|во)$""", RegexOption.IGNORE_CASE)

/**
 * Отрезает от запроса дату в конце. Одиночное число датой не считается:
 * иначе «2бИТСн 3» искал бы по дате. Невозможная дата («32.10») тоже —
 * тогда запрос целиком ищется как имя группы.
 */
internal fun parseInlineQuery(q: String, today: LocalDate): InlineQuery {
    val lower = q.lowercase()
    val found: Pair<String, LocalDate?>? = NUMERIC_DATE.find(lower)?.let { m ->
        val (d, mo, y) = m.destructured
        m.value to dateOf(d.toInt(), mo.toInt(), y.toIntOrNull()?.let { if (it < 100) 2000 + it else it }, today)
    } ?: WORD_DATE.find(lower)?.let { m ->
        val month = MONTH_STEMS.indexOfFirst { m.groupValues[2].startsWith(it) }
        if (month < 0) null else m.value to dateOf(m.groupValues[1].toInt(), month + 1, null, today)
    } ?: lower.substringAfterLast(' ').let { word ->
        val weekday = WEEKDAYS.indexOfFirst { word in it }
        val shift = RELATIVE_DAYS[word] ?: if (weekday < 0) null else (weekday + 1 - today.dayOfWeek.isoDayNumber + 7) % 7
        shift?.let { word to today.plus(it, DateTimeUnit.DAY) }
    }
    val (match, date) = found ?: return InlineQuery(q, null)
    if (date == null) return InlineQuery(q, null)
    return InlineQuery(q.dropLast(match.length).trim().replace(PREPOSITION, ""), date)
}

private fun dateOf(day: Int, month: Int, year: Int?, today: LocalDate): LocalDate? {
    val date = runCatching { LocalDate(year ?: today.year, month, day) }.getOrNull() ?: return null
    // Без года дата, прошедшая больше недели назад, — это уже следующий год: в декабре «15.01» — январь.
    return if (year == null && date < today.minus(7, DateTimeUnit.DAY)) date.plus(1, DateTimeUnit.YEAR) else date
}

/** Ключевые возможности приложения — для рекламной карточки, без номера версии. */
private val PROMO_FEATURES = listOf(
    "Расписание группы на неделю: числитель и знаменатель, окна, аудитории, сессия.",
    "Навигатор по ГК, Лаб и НК — маршрут до любого кабинета.",
    "Расписание преподавателей и свободные аудитории.",
    "Сравнение расписаний двух групп.",
    "Экзамены, график учебного процесса и учебный план.",
    "Заметки к парам, напоминания, выгрузка в календарь.",
    "Работает без интернета, даже когда лежит сайт МАДИ.",
    "Свои темы и цвета, 5 языков.",
    "Без аккаунтов, без рекламы, без трекеров.",
)
private const val PROMO_TITLE = "🎓 MadiEasy — расписание МАДИ в кармане"
private const val ANDROID_URL = "https://madieasy.ru/android/"

/**
 * Параметр `startapp=promo` отличает переходы из промо от обычных; WebApp
 * неизвестные значения игнорирует и показывает дефолтный экран.
 */
private fun promoDeepLink(bot: TelegramBot) = "https://t.me/${bot.username}?startapp=promo"

/**
 * Рекламная карточка rich-сообщением: листалка скриншотов, возможности
 * списком и кнопки. [shots] — `file_id` скриншотов (см. [PromoMedia]).
 */
private fun JsonArrayBuilder.addPromoRichArticle(bot: TelegramBot, shots: List<String>) {
    val html = buildString {
        append("<tg-slideshow>")
        shots.indices.forEach { append("<img src=\"tg://photo?id=shot$it\"/>") }
        append("</tg-slideshow>")
        append("<h3>$PROMO_TITLE</h3>")
        append("<ul>")
        PROMO_FEATURES.forEach { append("<li>$it</li>") }
        append("</ul>")
        append("<p>Подробнее: <a href=\"$LANDING_URL\">madieasy.ru/promo</a></p>")
        append("<p>Открывай в Telegram, в браузере на madieasy.ru или ставь на Android — из RuStore или с сайта: ")
        append("<a href=\"$ANDROID_URL\">madieasy.ru/android</a></p>")
        append("<tg-button-row align=\"center\">")
        append("<tg-button type=\"url\" style=\"primary\" url=\"${promoDeepLink(bot)}\">Открыть в Telegram</tg-button>")
        append("<tg-button type=\"url\" url=\"$RUSTORE_URL\">Скачать в RuStore</tg-button>")
        append("</tg-button-row>")
    }
    add(buildJsonObject {
        put("type", JsonPrimitive("article"))
        put("id", JsonPrimitive(PROMO_RESULT_ID))
        put("title", JsonPrimitive("📣 Пригласить в MadiEasy"))
        put("description", JsonPrimitive("Карточка MadiEasy со скриншотами и кнопками Telegram и RuStore"))
        put("thumbnail_url", JsonPrimitive("https://madieasy.ru/promo/shots/1-schedule.jpg"))
        put("input_message_content", buildJsonObject {
            put("rich_message", buildJsonObject {
                put("html", JsonPrimitive(html))
                put("media", buildJsonArray {
                    shots.forEachIndexed { i, fileId ->
                        add(buildJsonObject {
                            put("id", JsonPrimitive("shot$i"))
                            put("media", buildJsonObject {
                                put("type", JsonPrimitive("photo"))
                                put("media", JsonPrimitive(fileId))
                            })
                        })
                    }
                })
            })
        })
    })
}

/** Та же карточка обычным текстом — когда скриншоты показать не вышло. */
private fun JsonArrayBuilder.addPromoArticle(bot: TelegramBot) {
    val body = buildString {
        append("<b>$PROMO_TITLE</b>\n\n")
        PROMO_FEATURES.forEach { append("• $it\n") }
        append("\nПодробнее: $LANDING_URL\n\n")
        append("Открывай в Telegram, в браузере на madieasy.ru или ставь на Android — из RuStore или с сайта: $ANDROID_URL")
    }

    add(buildJsonObject {
        put("type", JsonPrimitive("article"))
        put("id", JsonPrimitive(PROMO_RESULT_ID))
        put("title", JsonPrimitive("📣 Пригласить в MadiEasy"))
        put("description", JsonPrimitive("Карточка MadiEasy с кнопками Telegram и RuStore"))
        put("input_message_content", buildJsonObject {
            put("message_text", JsonPrimitive(body))
            put("parse_mode", JsonPrimitive("HTML"))
            put("link_preview_options", buildJsonObject { put("is_disabled", JsonPrimitive(true)) })
        })
        put("reply_markup", buildJsonObject {
            put("inline_keyboard", buildJsonArray {
                add(buildJsonArray {
                    add(buildJsonObject {
                        put("text", JsonPrimitive("Открыть в Telegram"))
                        put("url", JsonPrimitive(promoDeepLink(bot)))
                    })
                    add(buildJsonObject {
                        put("text", JsonPrimitive("Скачать в RuStore"))
                        put("url", JsonPrimitive(RUSTORE_URL))
                    })
                })
            })
        })
    })
}

/**
 * start_param с датой карточки: `d20261024-group-1234` — webapp откроет
 * расписание на этот день (`main.js`). Дата спереди: в base64 имени
 * заочной группы бывают `-` и `_`, с конца её не отделить.
 */
internal fun datedStartParam(date: LocalDate?, param: String): String =
    if (date == null) param else "d%04d%02d%02d-%s".format(date.year, date.monthNumber, date.dayOfMonth, param)

/**
 * Deep-link, который открывает основной mini app бота с start_param=group-NNNN (или zgroup-… у
 * заочной). Чтобы это работало, у бота должен быть настроен «main mini app» через BotFather
 * (/setmainminiapp). Если клиент пользователя такой deep-link не понимает, откроется обычным URL.
 */
internal fun openAppLink(bot: TelegramBot, startParam: String) = "https://t.me/${bot.username}?startapp=$startParam"

internal fun openAppKeyboard(bot: TelegramBot, startParam: String): JsonObject = buildJsonObject {
    put("inline_keyboard", buildJsonArray {
        add(buildJsonArray {
            add(buildJsonObject {
                put("text", JsonPrimitive("Открыть в приложении"))
                put("url", JsonPrimitive(openAppLink(bot, startParam)))
            })
        })
    })
}

// ---- Рендер расписания в HTML для сообщений Telegram ----

internal fun formatScheduleMessage(
    group: Group,
    date: LocalDate,
    weekType: WeekType,
    schedule: WeekSchedule?,
    status: DayStatus = DayStatus.Regular,
    exams: ExamScheduleState? = null,
): String {
    val dayName = RU.daysFull[date.dayOfWeek.isoDayNumber - 1]
    val dateText = RU.dayMonth(date)
    // Числитель/знаменатель имеет смысл только в учебный день.
    val weekLabel = if (status != DayStatus.Regular) "" else when (weekType) {
        WeekType.NUMERATOR -> " · <i>числитель</i>"
        WeekType.DENOMINATOR -> " · <i>знаменатель</i>"
        WeekType.UNKNOWN -> ""
    }

    val header = "<h3>📚 ${escape(group.name)}</h3><p>$dayName, $dateText$weekLabel</p>"

    if (date.dayOfWeek == DayOfWeek.SUNDAY) {
        return "$header<p>Выходной день.</p>"
    }
    // Тип дня — из графика учебного процесса, как в приложении (ScheduleScreen).
    when (status) {
        is DayStatus.Holiday -> return "$header<p><b>${RU.dayStatusHoliday}</b></p>"
        is DayStatus.Vacation -> return header + statusText(RU.dayStatusVacation, status.rawTitle)
        is DayStatus.Internship -> return header + statusText(RU.dayStatusInternship, status.rawTitle)
        DayStatus.NotInSemester -> return "$header<p>${RU.dayStatusNotInSemester}.</p>"
        DayStatus.ExamSession -> return "$header<p><b>${RU.dayStatusExamSession}</b></p>${examDay(date, exams)}"
        DayStatus.Weekend, DayStatus.Regular -> Unit
    }

    if (schedule == null) return "$header<p>Расписание сейчас не загрузилось, посмотри его в приложении.</p>"

    // Занятия на весь день из блока МАДИ «Полнодневные занятия»: «День самостоятельной работы» и т. п.
    val allDay = schedule.allDayOn(date, weekType)
        .joinToString("") { "<p>🗓 Весь день: <b>${escape(it.title)}</b></p>" }
    val lessons = schedule.lessonsOn(date, weekType)
    if (lessons.isEmpty()) {
        return if (allDay.isNotEmpty()) "$header$allDay" else "$header<p>Нет занятий.</p>"
    }

    return buildString {
        append(header)
        append(allDay)
        append("<table bordered striped compact>")
        append("""<tr><th align="left">Время</th><th align="left">Пара</th><th align="center">Ауд.</th></tr>""")
        for (lesson in lessons) {
            append("""<tr><td valign="top"><b>${escape(lesson.time)}</b></td><td>""")
            append("<b>${escape(lesson.subject)}</b>")
            freqLabel(lesson.frequency).takeIf { it.isNotEmpty() }?.let { append(" <i>($it)</i>") }
            append("<br>${shortType(lesson.type)}")
            if (lesson.teacher.isNotBlank()) append(" · ${escape(lesson.teacher)}")
            append("""</td><td align="center" valign="top">${escape(lesson.room)}</td></tr>""")
        }
        append("</table>")
    }
}

/** «Каникулы» и, если в графике МАДИ своё название периода, оно строкой ниже. */
private fun statusText(title: String, raw: String): String {
    val detail = raw.takeIf { it.isNotBlank() && !it.equals(title, ignoreCase = true) }
    return "<p><b>$title</b>${detail?.let { "<br>${escape(it)}" }.orEmpty()}</p>"
}

/** Экзамены дня сессии; `null` в [exams] — расписание экзаменов не загрузилось. */
private fun examDay(date: LocalDate, exams: ExamScheduleState?): String = when (exams) {
    is ExamScheduleState.Ready -> {
        val day = exams.exams.filter { it.date == date }.sortedBy { it.dateTime }
        if (day.isEmpty()) {
            val next = exams.exams.filter { it.date > date }.minByOrNull { it.dateTime }
            "<p>В этот день экзаменов нет." +
                next?.let { " Ближайший — ${RU.dayMonth(it.date)}: <b>${escape(it.subject)}</b>." }.orEmpty() + "</p>"
        } else buildString {
            append("<table bordered striped compact>")
            append("""<tr><th align="left">Время</th><th align="left">Экзамен</th><th align="center">Ауд.</th></tr>""")
            for (exam in day) {
                append("""<tr><td valign="top"><b>${exam.dateTime.time}</b></td><td><b>${escape(exam.subject)}</b>""")
                if (exam.teacher.isNotBlank()) append("<br>${escape(exam.teacher)}")
                append("""</td><td align="center" valign="top">${escape(exam.room)}</td></tr>""")
            }
            append("</table>")
        }
    }
    is ExamScheduleState.NotYet -> "<p>${RU.examsAvailableFrom.replace("{date}", RU.dayMonth(exams.availableFrom))}</p>"
    ExamScheduleState.NoData -> "<p>${RU.dayStatusExamSessionStub}</p>"
    null -> "<p>Расписание экзаменов сейчас не загрузилось, посмотри его в приложении.</p>"
}

/** Пары заочной группы на [date]; `null` — дат с парами впереди нет. */
internal fun formatZaochMessage(name: String, date: LocalDate?, lessons: List<ZaochLesson>): String {
    val head = "<h3>📚 ${escape(name)}</h3>"
    if (date == null) return "$head<p>В этом семестре занятий больше нет.</p>"
    val header = "$head<p>${RU.daysFull[date.dayOfWeek.isoDayNumber - 1]}, ${RU.dayMonth(date)} · <i>заочное</i></p>"
    val day = lessons.filter { it.date == date }.sortedBy { it.time }
    if (day.isEmpty()) return "$header<p>Нет занятий.</p>"

    return buildString {
        append(header)
        append("<table bordered striped compact>")
        append("""<tr><th align="left">Время</th><th align="left">Пара</th><th align="center">Ауд.</th></tr>""")
        for (lesson in day) {
            append("""<tr><td valign="top"><b>${escape(lesson.time)}</b></td><td>""")
            append("<b>${escape(lesson.subject)}</b>")
            val meta = listOfNotNull("сессия".takeIf { lesson.isExam }, lesson.who.takeIf { it.isNotBlank() }?.let(::escape))
            if (meta.isNotEmpty()) append("<br>${meta.joinToString(" · ")}")
            append("""</td><td align="center" valign="top">${escape(lesson.room)}</td></tr>""")
        }
        append("</table>")
    }
}

private fun shortType(type: LessonType): String = when (type) {
    LessonType.LECTURE -> "лек."
    LessonType.PRACTICE -> "практ."
    LessonType.LAB -> "лаб."
    LessonType.OTHER -> "зан."
    LessonType.EXAM -> "экз."
}

private fun freqLabel(f: Frequency): String = when (f) {
    Frequency.NUMERATOR -> "числитель"
    Frequency.DENOMINATOR -> "знаменатель"
    Frequency.NUMERATOR_MONTHLY -> "числ., 1 р/мес"
    Frequency.DENOMINATOR_MONTHLY -> "знам., 1 р/мес"
    else -> ""
}

internal fun escape(s: String): String = s
    .replace("&", "&amp;")
    .replace("<", "&lt;")
    .replace(">", "&gt;")
