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
import su.spyme.madieasy.data.model.LessonType
import su.spyme.madieasy.data.model.WeekSchedule
import su.spyme.madieasy.data.model.WeekType
import su.spyme.madieasy.server.ServerConfig
import su.spyme.madieasy.server.service.MadiService

private val log = LoggerFactory.getLogger("WebhookRoute")
private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }
private val MOSCOW_TZ = TimeZone.of("Europe/Moscow")

// Слова, по которым в inline-режиме показываем не группы, а промо-карточку.
// На карточке кнопки на каждую поверхность (Telegram-приложение, RuStore),
// чтобы любой мог быстро поделиться ботом, не вводя ссылки руками.
private val PROMO_TRIGGERS = setOf("реклама", "promo", "share", "поделиться")
private const val PROMO_RESULT_ID = "promo-v3"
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
                log.warn("Хэндлер update'а упал: ${it.message}", it)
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

private inline fun timed(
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
        // Пишем chat.id в лог — админу удобно сходить в docker logs и
        // вытащить свой ADMIN_CHAT_ID для Telegram-receiver'а
        // Alertmanager'а.
        val username = (chat["username"] as? JsonPrimitive)?.content
        log.info("/start от chat.id=$chatId username=${username ?: "<нет>"}")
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

    // Считаем «форму» запроса: длину и состав символов — содержит ли
    // цифры (скорее всего ищут номер группы), только буквы (скорее всего
    // ищут по факультету/кафедре) или смешанное. Сам текст никуда не
    // пишем — чтобы поисковые истории пользователей не утекали в метрики.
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
            .take(8) // На каждую группу делаем 2 карточки (сегодня + завтра); лимит Telegram — 50 результатов.
    }

    if (matches.isEmpty()) {
        registry?.counter("bot_inline_query_results_total", "outcome", "no_match")?.increment()
        bot.answerInlineQuery(queryId, buildJsonArray { /* пусто */ }, cacheTimeSec = 5)
        return
    }
    registry?.counter("bot_inline_query_results_total", "outcome", "match")?.increment()
    registry?.summary("bot_inline_query_matches")?.record(matches.size.toDouble())

    // Здесь `inline_match` НЕ пишем. Каждое нажатие клавиши — это новый
    // inline_query, и если логировать здесь, любая «промежуточная»
    // группа из подсказок раздувалась бы так, будто её реально выбрали.
    // Реальный сигнал «пользователь выбрал группу» приходит отдельно —
    // в chosen_inline_result, см. ниже.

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

// ---- Сборка результатов для inline-режима ----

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
            // Rich-сообщение: заголовок, разделитель и карточка-цитата на
            // каждую пару вместо сплошного текста. Автоопределение сущностей
            // выключено — иначе номера аудиторий и групп Телеграм подсвечивает
            // как телефоны и хэштеги.
            put("rich_message", buildJsonObject {
                put("html", JsonPrimitive(body))
                put("skip_entity_detection", JsonPrimitive(true))
            })
        })
        put("reply_markup", openAppKeyboard(bot, group))
    })
}

private fun JsonArrayBuilder.addPromoArticle(bot: TelegramBot) {
    // Параметр `startapp=promo` пригодится потом — в WebApp по нему
    // можно будет отличать переходы из промо от обычных. Сейчас WebApp
    // неизвестные значения просто игнорирует и показывает дефолтный
    // экран, что для холодного пользователя ровно то, что надо.
    val deepLink = "https://t.me/${bot.username}?startapp=promo"
    val body = """
        Приглашаю принять участие в открытом бета-тестировании моего нового
        удобного приложения для просмотра расписания занятий в МАДИ.
        
        🎓 <b>MadiEasy</b> — расписание МАДИ в кармане

        Что внутри:
        • Расписание — числитель/знаменатель, окна, аудитории.
        • Быстрый просмотр расписания экзаменов.
        • Поиск преподавателей и просмотр их расписания.
        • Может работать без интернета и даже если сломался сайт МАДИ.
        • Тёмная/светлая или полностью своя тема оформления.
        • Поддерживает Русский, английский, французский и арабский языки.
        • Без аккаунтов, без рекламы, без трекеров. Приватно. Анонимно.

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
    // Deep-link, который открывает основной mini app бота с
    // start_param=group-NNNN. Чтобы это работало, у бота должен быть
    // настроен «main mini app» через BotFather (/setmainminiapp). Если
    // клиент пользователя такой deep-link не понимает, откроется
    // обычным URL.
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

// ---- Рендер расписания в HTML для сообщений Telegram ----

internal fun formatScheduleMessage(
    group: Group,
    date: LocalDate,
    weekType: WeekType,
    schedule: WeekSchedule?,
): String {
    val dayIdx = date.dayOfWeek.isoDayNumber - 1
    val dayName = DAY_NAMES_RU.getOrNull(dayIdx) ?: "?"
    val dateText = "${date.dayOfMonth} ${MONTHS_GENITIVE[date.monthNumber - 1]}"
    val weekLabel = when (weekType) {
        WeekType.NUMERATOR -> " · <i>числитель</i>"
        WeekType.DENOMINATOR -> " · <i>знаменатель</i>"
        WeekType.UNKNOWN -> ""
    }

    val header = "<h3>📚 ${escape(group.name)}</h3><p>$dayName, $dateText$weekLabel</p>"

    if (date.dayOfWeek == DayOfWeek.SUNDAY) {
        return "$header<p>Выходной день.</p>"
    }

    val daySchedule = findDay(schedule, dayIdx)
    val lessons = daySchedule?.lessons?.filter { showInWeek(it.frequency, weekType) }.orEmpty()
    if (lessons.isEmpty()) {
        return "$header<p>Нет занятий.</p>"
    }

    return buildString {
        append(header)
        append("<table bordered striped compact>")
        append("""<tr><th align="left">Время</th><th align="left">Пара</th><th align="center">Ауд.</th></tr>""")
        for (lesson in lessons) {
            append("""<tr><td valign="top"><b>${escape(lesson.time)}</b></td><td>""")
            append("<b>${escape(lesson.subject)}</b>")
            if (lesson.frequency == Frequency.NUMERATOR || lesson.frequency == Frequency.DENOMINATOR ||
                lesson.frequency == Frequency.NUMERATOR_MONTHLY || lesson.frequency == Frequency.DENOMINATOR_MONTHLY
            ) {
                append(" <i>(${freqLabel(lesson.frequency)})</i>")
            }
            append("<br>${shortType(lesson.type)}")
            if (lesson.teacher.isNotBlank()) append(" · ${escape(lesson.teacher)}")
            append("""</td><td align="center" valign="top">${escape(lesson.room)}</td></tr>""")
        }
        append("</table>")
    }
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
    LessonType.EXAM -> "экз."
}

private fun freqLabel(f: Frequency): String = when (f) {
    Frequency.NUMERATOR -> "числитель"
    Frequency.DENOMINATOR -> "знаменатель"
    Frequency.NUMERATOR_MONTHLY -> "числ., 1 р/мес"
    Frequency.DENOMINATOR_MONTHLY -> "знам., 1 р/мес"
    else -> ""
}

/** Меняет числитель на знаменатель (и наоборот), если при переходе на дату пересекли границу понедельника. */
private fun weekTypeFor(today: WeekType, fromDate: LocalDate, toDate: LocalDate): WeekType {
    val fromMonday = fromDate.minus(fromDate.dayOfWeek.isoDayNumber - 1, DateTimeUnit.DAY)
    val toMonday = toDate.minus(toDate.dayOfWeek.isoDayNumber - 1, DateTimeUnit.DAY)
    val weeksDiff = (toMonday.toEpochDays() - fromMonday.toEpochDays()) / 7
    if (weeksDiff % 2 == 0) return today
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
