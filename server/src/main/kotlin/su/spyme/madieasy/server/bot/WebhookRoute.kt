package su.spyme.madieasy.server.bot

import io.ktor.http.HttpStatusCode
import io.ktor.server.request.receiveText
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.post
import io.micrometer.core.instrument.MeterRegistry
import io.micrometer.core.instrument.Timer
import kotlinx.coroutines.launch
import kotlinx.datetime.Clock
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.DayOfWeek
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
import org.slf4j.LoggerFactory
import su.spyme.madieasy.data.model.DaySchedule
import su.spyme.madieasy.data.model.Frequency
import su.spyme.madieasy.data.model.Group
import su.spyme.madieasy.data.model.Lesson
import su.spyme.madieasy.data.model.LessonType
import su.spyme.madieasy.data.model.WeekSchedule
import su.spyme.madieasy.data.model.WeekType
import su.spyme.madieasy.server.ServerConfig
import su.spyme.madieasy.server.service.MadiService

private val log = LoggerFactory.getLogger("WebhookRoute")
private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }
private val MOSCOW_TZ = TimeZone.of("Europe/Moscow")

// Inline triggers that surface the promo card (instead of the group-search
// path). The card carries one CTA per app surface so anyone can share the
// bot in a chat without typing the URLs by hand.
private val PROMO_TRIGGERS = setOf("реклама", "promo", "share", "поделиться")
private const val PROMO_RESULT_ID = "promo-v1"
private const val RUSTORE_URL = "https://www.rustore.ru/catalog/app/su.spyme.madieasy"
private const val LANDING_URL = "https://spyme.su/jobs/madieasy/"

private val DAY_NAMES_RU_SHORT = listOf("пн", "вт", "ср", "чт", "пт", "сб", "вс")
private val DAY_NAMES_RU = listOf("Понедельник", "Вторник", "Среда", "Четверг", "Пятница", "Суббота", "Воскресенье")
private val MONTHS_GENITIVE = listOf(
    "января", "февраля", "марта", "апреля", "мая", "июня",
    "июля", "августа", "сентября", "октября", "ноября", "декабря"
)

fun Route.botRoutes(
    config: ServerConfig,
    bot: TelegramBot,
    service: MadiService,
    registry: MeterRegistry? = null,
) {
    post(config.webhookPath) {
        val raw = call.receiveText()
        call.respond(HttpStatusCode.OK)

        call.application.launch {
            runCatching {
                val update = json.parseToJsonElement(raw).jsonObject
                handleUpdate(update, bot, service, registry)
            }.onFailure {
                log.warn("Update handler failed: ${it.message}", it)
            }
        }
    }
}

private suspend fun handleUpdate(
    update: JsonObject,
    bot: TelegramBot,
    service: MadiService,
    registry: MeterRegistry?,
) {
    val type = when {
        update["message"] != null -> "message"
        update["inline_query"] != null -> "inline_query"
        update["chosen_inline_result"] != null -> "chosen_inline_result"
        update["callback_query"] != null -> "callback_query"
        else -> "unknown"
    }
    registry?.counter("bot_updates_total", "type", type)?.increment()

    update["message"]?.jsonObject?.let {
        timed(registry, "message") { handleMessage(it, bot) }
        return
    }
    update["inline_query"]?.jsonObject?.let {
        timed(registry, "inline_query") { handleInlineQuery(it, bot, service, registry) }
        return
    }
    update["chosen_inline_result"]?.jsonObject?.let {
        timed(registry, "chosen_inline_result") { handleChosenInlineResult(it, service) }
        return
    }
}

private suspend inline fun timed(
    registry: MeterRegistry?,
    handler: String,
    block: () -> Unit,
) {
    val r = registry ?: return run { block() }
    val sample = Timer.start(r)
    var outcome = "ok"
    try {
        block()
    } catch (e: Throwable) {
        outcome = "error"
        throw e
    } finally {
        sample.stop(r.timer("bot_handler_seconds", "handler", handler, "outcome", outcome))
    }
}

private suspend fun handleMessage(message: JsonObject, bot: TelegramBot) {
    val chat = message["chat"]?.jsonObject ?: return
    val chatId = (chat["id"] as? JsonPrimitive)?.content?.toLongOrNull() ?: return
    val text = (message["text"] as? JsonPrimitive)?.content ?: return

    if (text.startsWith("/start")) {
        // Log chat.id so the admin can pick their ADMIN_CHAT_ID out of
        // docker logs for the Alertmanager Telegram receiver.
        val username = (chat["username"] as? JsonPrimitive)?.content
        log.info("/start from chat.id=$chatId username=${username ?: "<none>"}")
        val replyMarkup = buildJsonObject {
            put("inline_keyboard", buildJsonArray {
                add(buildJsonArray {
                    add(buildJsonObject {
                        put("text", JsonPrimitive("Открыть расписание"))
                        put("web_app", buildJsonObject { put("url", JsonPrimitive(bot.webappBaseUrl)) })
                    })
                })
            })
        }
        bot.sendMessage(
            chatId,
            "Привет! Я бот <b>MadiEasy</b> — открой WebApp кнопкой ниже, чтобы увидеть своё расписание.\n\n" +
                "В любом чате введи <code>@${bot.username} группа</code> — найду расписание и пришлю на сегодня или завтра.",
            replyMarkup,
        )
    }
}

private suspend fun handleInlineQuery(
    query: JsonObject,
    bot: TelegramBot,
    service: MadiService,
    registry: MeterRegistry?,
) {
    val queryId = (query["id"] as? JsonPrimitive)?.content ?: return
    val q = (query["query"] as? JsonPrimitive)?.content.orEmpty().trim()

    // Anonymised shape statistics: length distribution + whether the query
    // contains digits (probably "find by group number") vs only letters
    // (probably "find by faculty / chair name"). We never log the actual
    // text — keeping bot users' search history out of our metrics.
    if (registry != null) {
        registry.summary("bot_inline_query_length").record(q.length.toDouble())
        val shape = when {
            q.isEmpty() -> "empty"
            q.any { it.isDigit() } && q.any { it.isLetter() } -> "mixed"
            q.any { it.isDigit() } -> "numeric"
            q.any { it.isLetter() } -> "alpha"
            else -> "other"
        }
        registry.counter("bot_inline_query_shape_total", "shape", shape).increment()
    }

    if (PROMO_TRIGGERS.any { q.equals(it, ignoreCase = true) }) {
        val results = buildJsonArray { addPromoArticle(bot) }
        bot.answerInlineQuery(queryId, results, cacheTimeSec = 60)
        registry?.counter("bot_inline_query_results_total", "outcome", "promo")?.increment()
        return
    }

    val matches: List<Group> = if (q.isBlank()) emptyList() else {
        runCatching { service.getGroups() }.getOrDefault(emptyList())
            .filter { it.name.contains(q, ignoreCase = true) }
            .take(8) // each group yields 3 results → Telegram cap is 50
    }

    if (matches.isEmpty()) {
        registry?.counter("bot_inline_query_results_total", "outcome", "no_match")?.increment()
        bot.answerInlineQuery(queryId, buildJsonArray { /* empty */ }, cacheTimeSec = 5)
        return
    }
    registry?.counter("bot_inline_query_results_total", "outcome", "match")?.increment()
    registry?.summary("bot_inline_query_matches")?.record(matches.size.toDouble())

    // We DON'T log `inline_match` here. Every keystroke fires a fresh
    // inline_query and inflates every typed-on group as if a real user
    // had picked it — see commit when we switched to chosen_inline_result
    // for the actual "user picked this group" signal.

    val today = Clock.System.now().toLocalDateTime(MOSCOW_TZ).date
    val tomorrow = today.plus(1, DateTimeUnit.DAY)
    val weekType = runCatching { service.getWeekType() }.getOrDefault(WeekType.UNKNOWN)

    val results = buildJsonArray {
        matches.forEach { group ->
            val schedule = runCatching { service.getSchedule(group.id) }.getOrNull()
            addScheduleArticle(group, today, weekType, schedule, "today", bot)
            addScheduleArticle(group, tomorrow, weekTypeFor(weekType, today, tomorrow), schedule, "tomorrow", bot)
        }
    }
    bot.answerInlineQuery(queryId, results, cacheTimeSec = 30)
}

/**
 * Telegram delivers `chosen_inline_result` updates only after the user
 * actually taps one of the inline suggestions — this is the signal we
 * want for "group picked via inline mode", as opposed to "group surfaced
 * by a typeahead keystroke" which is what `inline_query` represents.
 *
 * The `result_id` we put on each article is `"${group.id}-today"` or
 * `"${group.id}-tomorrow"` (see [addScheduleArticle]), so we parse the
 * leading int and resolve the group through the same cached list the
 * inline query used. Requires `chosen_inline_result` to be enabled
 * in BotFather (/setinlinefeedback) AND included in our setWebhook
 * `allowed_updates`.
 */
private suspend fun handleChosenInlineResult(
    chosen: JsonObject,
    service: MadiService,
) {
    val resultId = (chosen["result_id"] as? JsonPrimitive)?.content ?: return
    val groupId = resultId.substringBefore('-').toIntOrNull() ?: return
    val group = runCatching { service.getGroups() }.getOrDefault(emptyList())
        .firstOrNull { it.id == groupId } ?: return

    val inlineLog = LoggerFactory.getLogger("AppEvents")
    try {
        org.slf4j.MDC.put("name", "inline_match")
        org.slf4j.MDC.put("app", "bot")
        org.slf4j.MDC.put("groupId", group.id.toString())
        org.slf4j.MDC.put("groupName", group.name)
        org.slf4j.MDC.put("kind", "event")
        inlineLog.info("inline_match")
    } finally {
        org.slf4j.MDC.remove("name")
        org.slf4j.MDC.remove("app")
        org.slf4j.MDC.remove("groupId")
        org.slf4j.MDC.remove("groupName")
        org.slf4j.MDC.remove("kind")
    }
}

// ---- Result builders ----

private fun JsonArrayBuilder.addScheduleArticle(
    group: Group,
    date: LocalDate,
    weekType: WeekType,
    schedule: WeekSchedule?,
    kind: String,
    bot: TelegramBot,
) {
    val dayLabel = if (kind == "today") "сегодня" else "завтра"
    val dayName = DAY_NAMES_RU_SHORT.getOrNull(date.dayOfWeek.isoDayNumber - 1) ?: "?"
    val dateText = "${date.dayOfMonth} ${MONTHS_GENITIVE[date.monthNumber - 1]}, $dayName"
    val title = "Расписание $dayLabel — ${group.name}"
    val body = formatScheduleMessage(group, date, weekType, schedule)

    add(buildJsonObject {
        put("type", JsonPrimitive("article"))
        put("id", JsonPrimitive("${group.id}-$kind"))
        put("title", JsonPrimitive(title))
        put("description", JsonPrimitive(dateText))
        put("input_message_content", buildJsonObject {
            put("message_text", JsonPrimitive(body))
            put("parse_mode", JsonPrimitive("HTML"))
            put("link_preview_options", buildJsonObject { put("is_disabled", JsonPrimitive(true)) })
        })
        put("reply_markup", openAppKeyboard(bot, group))
    })
}

private fun JsonArrayBuilder.addPromoArticle(bot: TelegramBot) {
    // `startapp=promo` lets the WebApp side tell promo opens from organic
    // ones later; today the WebApp ignores unknown values and just shows
    // the default screen, which is the right UX for a cold viewer anyway.
    val deepLink = "https://t.me/${bot.username}?startapp=promo"
    val body = """
        🎓 <b>MadiEasy</b> — расписание МАДИ в кармане

        Приглашаю принять участие в открытом бета-тестировании нового удобного приложения для просмотра расписания занятий в МАДИ.

        Что внутри:
        • Расписание очного и заочного отделений — числитель/знаменатель, окна, аудитории и преподаватели
        • Виджет на главный экран и уведомления о парах
        • Поиск преподавателя и свободной аудитории
        • Сравнение расписаний разных групп
        • Полностью офлайн, тёмная тема, экспорт в .ics
        • Без аккаунтов, без рекламы, без трекеров

        Подробнее: $LANDING_URL

        Открывай в Telegram или ставь Android-приложение из RuStore — кнопки ниже.
    """.trimIndent()

    add(buildJsonObject {
        put("type", JsonPrimitive("article"))
        put("id", JsonPrimitive(PROMO_RESULT_ID))
        put("title", JsonPrimitive("📣 Пригласить в MadiEasy"))
        put("description", JsonPrimitive("Рекламная карточка с кнопками Telegram и RuStore"))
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
                        put("url", JsonPrimitive(deepLink))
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

private fun openAppKeyboard(bot: TelegramBot, group: Group): JsonObject {
    // Deep link that opens the bot's main mini app with a start_param.
    // Requires the bot's main mini app to be configured in BotFather
    // (/setmainminiapp). Falls back to a regular URL if the user's client
    // doesn't recognize the deep link.
    val deepLink = "https://t.me/${bot.username}?startapp=group-${group.id}"
    return buildJsonObject {
        put("inline_keyboard", buildJsonArray {
            add(buildJsonArray {
                add(buildJsonObject {
                    put("text", JsonPrimitive("Открыть в приложении"))
                    put("url", JsonPrimitive(deepLink))
                })
            })
        })
    }
}

// ---- Schedule → HTML ----

private fun formatScheduleMessage(
    group: Group,
    date: LocalDate,
    weekType: WeekType,
    schedule: WeekSchedule?,
): String {
    val dayIdx = date.dayOfWeek.isoDayNumber - 1
    val dayName = DAY_NAMES_RU.getOrNull(dayIdx) ?: "?"
    val dateText = "${date.dayOfMonth} ${MONTHS_GENITIVE[date.monthNumber - 1]}"
    val weekLabel = when (weekType) {
        WeekType.NUMERATOR -> " · Числитель"
        WeekType.DENOMINATOR -> " · Знаменатель"
        WeekType.UNKNOWN -> ""
    }

    val header = "📚 <b>${escape(group.name)}</b> — $dayName, $dateText$weekLabel"

    if (date.dayOfWeek == DayOfWeek.SUNDAY) {
        return "$header\n\nВыходной день."
    }

    val daySchedule = findDay(schedule, dayIdx)
    val lessons = daySchedule?.lessons?.filter { showInWeek(it.frequency, weekType) }.orEmpty()
    if (lessons.isEmpty()) {
        return "$header\n\nНет занятий."
    }

    val body = buildString {
        for ((idx, lesson) in lessons.withIndex()) {
            // Blank line before the first lesson (after header) and between lessons.
            append(if (idx == 0) "\n\n" else "\n")
            val parts = mutableListOf<String>()
            parts += "<b>${escape(lesson.time)}</b>"
            parts += "[${shortType(lesson.type)}]"
            if (lesson.room.isNotBlank()) parts += "ауд. ${escape(lesson.room)}"
            append(parts.joinToString(" "))
            append('\n')
            append("• <b>${escape(lesson.subject)}</b>")
            if (lesson.frequency == Frequency.NUMERATOR || lesson.frequency == Frequency.DENOMINATOR ||
                lesson.frequency == Frequency.NUMERATOR_MONTHLY || lesson.frequency == Frequency.DENOMINATOR_MONTHLY
            ) {
                append(" <i>(${freqLabel(lesson.frequency)})</i>")
            }
            if (lesson.teacher.isNotBlank()) {
                append("\n👤 ${escape(lesson.teacher)}")
            }
        }
    }

    return header + body
}

private fun findDay(schedule: WeekSchedule?, dayIdx: Int): DaySchedule? {
    if (schedule == null || dayIdx >= 6) return null
    val target = listOf("понедельник", "вторник", "среда", "четверг", "пятница", "суббота")[dayIdx]
    return schedule.days.firstOrNull { it.dayOfWeek.lowercase().contains(target) }
}

private fun showInWeek(frequency: Frequency, weekType: WeekType): Boolean = when (frequency) {
    Frequency.WEEKLY -> true
    Frequency.NUMERATOR, Frequency.NUMERATOR_MONTHLY ->
        weekType == WeekType.NUMERATOR || weekType == WeekType.UNKNOWN
    Frequency.DENOMINATOR, Frequency.DENOMINATOR_MONTHLY ->
        weekType == WeekType.DENOMINATOR || weekType == WeekType.UNKNOWN
    Frequency.OTHER -> true
}

private fun shortType(type: LessonType): String = when (type) {
    LessonType.LECTURE -> "лек."
    LessonType.PRACTICE -> "практ."
    LessonType.LAB -> "лаб."
    LessonType.OTHER -> "зан."
}

private fun freqLabel(f: Frequency): String = when (f) {
    Frequency.NUMERATOR -> "числитель"
    Frequency.DENOMINATOR -> "знаменатель"
    Frequency.NUMERATOR_MONTHLY -> "числ., 1 р/мес"
    Frequency.DENOMINATOR_MONTHLY -> "знам., 1 р/мес"
    else -> ""
}

/** Flips the week type when moving across a Monday boundary. */
private fun weekTypeFor(today: WeekType, fromDate: LocalDate, toDate: LocalDate): WeekType {
    val fromMonday = fromDate.minus(fromDate.dayOfWeek.isoDayNumber - 1, DateTimeUnit.DAY)
    val toMonday = toDate.minus(toDate.dayOfWeek.isoDayNumber - 1, DateTimeUnit.DAY)
    val weeksDiff = (toMonday.toEpochDays() - fromMonday.toEpochDays()) / 7
    if (weeksDiff % 2 == 0 || today == WeekType.UNKNOWN) return today
    return when (today) {
        WeekType.NUMERATOR -> WeekType.DENOMINATOR
        WeekType.DENOMINATOR -> WeekType.NUMERATOR
        WeekType.UNKNOWN -> WeekType.UNKNOWN
    }
}

private fun escape(s: String): String = s
    .replace("&", "&amp;")
    .replace("<", "&lt;")
    .replace(">", "&gt;")
