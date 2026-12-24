package su.spyme.madieasy.server.bot

import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.application.application
import io.ktor.server.request.receiveText
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.post
import io.micrometer.core.instrument.MeterRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.datetime.Clock
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.plus
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.slf4j.LoggerFactory
import su.spyme.madieasy.data.model.Group
import su.spyme.madieasy.data.model.weekTypeForDate
import su.spyme.madieasy.server.rollcall.BotCommands
import su.spyme.madieasy.server.rollcall.maxEvent
import su.spyme.madieasy.server.rollcall.maxMessage
import su.spyme.madieasy.server.rollcall.str
import su.spyme.madieasy.server.service.MadiService
import su.spyme.madieasy.server.webapp.ZaochPages
import su.spyme.madieasy.server.webapp.zaochStartParam
import java.security.MessageDigest

const val MAX_WEBHOOK_PATH = "/bot/max"
private const val SECRET_HEADER = "X-Max-Bot-Api-Secret"
internal val MAX_UPDATE_TYPES = listOf(
    "bot_started", "bot_stopped", "message_created", "message_callback",
    "bot_added", "bot_removed", "bot_admin_permissions_changed", "chat_title_changed",
)

private val log = LoggerFactory.getLogger("MaxRoute")

private const val HOW_TO_SEARCH = "Напиши группу, например <b>1бИТСн3</b>, и я пришлю пары на сегодня и завтра. " +
    "Нужен другой день – допиши дату: <b>1бИТСн3 24.10</b>."
private val GREETING = MaxMessage(
    "Привет! Я бот <b>MadiEasy</b> с расписанием МАДИ. Всё расписание, экзамены и навигатор – по кнопке ниже.\n\n$HOW_TO_SEARCH",
)
private val UNAVAILABLE = MaxMessage("Список групп сейчас не загружается, попробуй позже.")
private const val MAX_CHOICES = 20
private val NOT_FOUND = MaxMessage("Не нашёл такую группу.\n\n$HOW_TO_SEARCH")

/**
 * Вебхук бота MAX. Токен есть только у экземпляра с ботом, а адрес webapp ведёт
 * и на копии: они пересылают событие на [upstream], секрет сверяет тот, у кого [bot].
 * Без [commands] (нет базы) бот отвечает только в личке.
 */
fun Route.maxRoutes(
    bot: MaxBot?,
    service: MadiService,
    registry: MeterRegistry,
    upstream: String?,
    client: HttpClient,
    commands: BotCommands? = null,
    zaoch: () -> ZaochPages = { ZaochPages(emptyMap(), Instant.DISTANT_PAST) },
) {
    if (bot != null) post(MAX_WEBHOOK_PATH) {
        val secret = call.request.headers[SECRET_HEADER].orEmpty()
        if (!MessageDigest.isEqual(secret.toByteArray(), bot.webhookSecret.toByteArray())) {
            registry.counter("max_updates_rejected_total").increment()
            return@post call.respond(HttpStatusCode.Forbidden)
        }
        val raw = call.receiveText()
        // Без быстрого 200 MAX пришлёт событие ещё раз.
        call.respond(HttpStatusCode.OK)
        val app = call.application
        app.launch {
            runCatching {
                val update = Json.parseToJsonElement(raw).jsonObject
                val type = update.str("update_type")
                registry.counter("max_updates_total", "type", type?.takeIf { it in MAX_UPDATE_TYPES } ?: "unknown").increment()
                val message = maxMessage(update)
                if (message == null) {
                    commands?.maxEvent(update, bot)
                    return@launch
                }
                if (commands?.message(message) == true || !message.private) return@launch
                val text = message.text?.takeUnless { it.isEmpty() || it.startsWith("/") }
                bot.send(message.chatId, if (text == null) GREETING else answerMax(text, service, zaoch, app))
            }.onFailure { log.warn("Событие MAX не обработано: ${it.message}", it) }
        }
    } else if (upstream != null) post(MAX_WEBHOOK_PATH) {
        val secret = call.request.headers[SECRET_HEADER] ?: return@post call.respond(HttpStatusCode.Forbidden)
        val raw = call.receiveText()
        val status = runCatching {
            client.post("$upstream$MAX_WEBHOOK_PATH") {
                header(SECRET_HEADER, secret)
                contentType(ContentType.Application.Json)
                setBody(raw)
            }.status
        }.getOrElse {
            log.warn("Бот MAX: upstream не ответил: ${it.message}")
            HttpStatusCode.BadGateway
        }
        call.respond(status)
    }
}

/** Расписание группы из [text], выбор из нескольких подходящих или подсказка, как искать. */
internal suspend fun answerMax(
    text: String,
    service: MadiService,
    zaoch: () -> ZaochPages,
    background: CoroutineScope,
    today: LocalDate = Clock.System.now().toLocalDateTime(MOSCOW_TZ).date,
): MaxMessage {
    val (name, date) = parseInlineQuery(text, today)
    val groups = runCatching { service.getGroups() }.getOrNull()
    val (matches, extramural) = findGroups(name, groups.orEmpty(), zaoch, Int.MAX_VALUE)
    // «1бИТС3» целиком подходит и под «1бИТС3у»: точное имя важнее.
    val group = matches.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: matches.singleOrNull()?.takeIf { extramural.isEmpty() }
    if (group != null) return fullTimeAnswer(group, date, today, service, background)
    val zaochGroup = extramural.firstOrNull { it.key.equals(name, ignoreCase = true) } ?: extramural.singleOrNull()?.takeIf { matches.isEmpty() }
    if (zaochGroup != null) {
        val (zaochName, lessons) = zaochGroup
        val shown = date ?: lessons.filter { it.date >= today }.minOfOrNull { it.date }
        return MaxMessage(maxHtml(formatZaochMessage(zaochName, shown, lessons)), datedStartParam(shown, zaochStartParam(zaochName)))
    }
    val names = matches.map { it.name } + extramural.map { it.key }
    if (names.isEmpty()) return if (groups == null) UNAVAILABLE else NOT_FOUND
    val suffix = date?.let { " %02d.%02d.%d".format(it.dayOfMonth, it.monthNumber, it.year) }.orEmpty()
    val more = if (names.size > MAX_CHOICES) " Показаны не все: если твоей нет, напиши название полнее." else ""
    return MaxMessage("Подходит несколько групп, выбери свою.$more", choices = names.take(MAX_CHOICES).map { it + suffix })
}

private suspend fun fullTimeAnswer(
    group: Group,
    date: LocalDate?,
    today: LocalDate,
    service: MadiService,
    background: CoroutineScope,
): MaxMessage {
    val days = if (date != null) listOf(date to "d$date") else listOf(today to "today", today.plus(1, DateTimeUnit.DAY) to "tomorrow")
    val weekType = service.weekTypeOrFallback()
    val weekCalendar = runCatching { service.getWeekCalendar() }.getOrDefault(emptyList())
    val loaded = loadGroupDays(listOf(group), days.map { it.first }, service, background).single()
    val cards = fullTimeCards(days, date != null, today, loaded.calendar, loaded.exams)
    val html = cards.joinToString("\n\n") {
        maxHtml(formatScheduleMessage(group, it.date, weekTypeForDate(today, it.date, weekType, weekCalendar), loaded.schedule, it.status, loaded.exams))
    }
    return MaxMessage(html, datedStartParam(cards.singleOrNull()?.date, "group-${group.id}"))
}

private val TABLE_HEAD = Regex("<tr><th.*?</tr>")
private val TABLE_ROW = Regex("""<tr><td valign="top">(.*?)</td><td>(.*?)</td><td align="center" valign="top">(.*?)</td></tr>""")

/** Карточка для Telegram в разметке MAX: таблиц, абзацев и заголовков там нет, только `<b>`, `<i>` и переносы. */
internal fun maxHtml(html: String): String = html
    .replace(TABLE_HEAD, "")
    .replace(TABLE_ROW) { row ->
        val (time, lesson, room) = row.destructured
        "\n$time${if (room.isBlank()) "" else " · $room"}\n$lesson\n"
    }
    .replace("<h3>", "<b>").replace("</h3>", "</b>\n")
    .replace("</p>", "\n").replace("<br>", "\n")
    .replace(Regex("</?(p|table)[^>]*>"), "")
    .trim()
