package su.spyme.madieasy.server.assistant

import net.logstash.logback.marker.Markers
import org.slf4j.LoggerFactory
import java.util.Locale

private val log = LoggerFactory.getLogger("AssistantQuestions")

/**
 * Вопрос помощнику строкой лога – по ним считаем статистику в Grafana и находим, чего не хватает базе
 * знаний и примерам. Вместо человека – код, по которому его не узнать ([Ask.asker]); беседы и группы нет, личное
 * из текста вырезано ([scrub]).
 * Что и на сколько сохраняется, обещано в политике конфиденциальности, раздел 6.
 */
internal fun logQuestion(ask: Ask, reply: Reply, trace: Assistant.Trace) {
    // Inline присылает вопрос на каждую букву, а в лог идёт отправленный.
    if (ask.preview) return
    val outcome = when {
        reply.needsGroup -> "no_group"
        reply.notFound -> "not_found"
        trace.by == "none" -> "unknown"
        reply.options.isNotEmpty() && trace.intent != Intent.HELP.name -> "choice"
        else -> "answered"
    }
    val fields = mapOf(
        // Кнопка записи базы знаний – не текст человека, а её номер.
        "question" to scrub(ask.text),
        "choiceOf" to ask.choiceOf?.let(::scrub),
        "source" to ask.source,
        "asker" to ask.asker,
        "intent" to trace.intent,
        "foundBy" to trace.by,
        "outcome" to outcome,
        "followUp" to (ask.dialog != null).toString(),
        "closeness" to trace.closeness?.let { "%.2f".format(Locale.ROOT, it) },
        "entry" to trace.entry?.toString(),
    )
    log.info(Markers.appendEntries(fields.filterValues { it != null }), "assistant_question")
}

/** Дата через пробел после целого номера (от 10 цифр) – уже не его продолжение. */
private val NOT_DATE = "(?!(?<=" + """\d[\s().-]{0,3}""".repeat(10) + """)\s\d{1,2}\.(0?[1-9]|1[0-2])\.(19|20)\d\d(?!\.?\d))"""

private val PRIVATE = listOf(
    // Имя ящика ограничено, чтобы длинная строка без «@» не перебиралась с каждого места. Адреса бывают и кириллицей.
    Regex("""[^\s@,;:<>()]{1,100}@[^\s@,;:<>()]+""") to "[почта]",
    Regex("""@[\p{L}\p{N}_]+""") to "[имя]",
    // Телефоны (и с точками), номера зачёток и документов; даты и имена групп короче.
    Regex("""(\+?\d[\s(.-]{0,3})?\d{3}[\s).-]{0,3}\d{3}[\s.-]{0,3}\d{2}[\s.-]{0,3}\d{2}|\+\d($NOT_DATE[\d\s().-]){7,}\d|\d($NOT_DATE[\d\s()-]){7,}\d|\d{5,}""") to "[номер]",
)

/** Зоны, по которым адрес узнаётся и без пути: иначе ссылкой стало бы имя «John.Smith» или слипшиеся предложения. */
private const val ZONES = "ru|su|com|net|org|info|biz|io|me|app|dev|online|site|store|shop|xyz|link|club|by|kz|ua|uz|eu|" +
    "xn--[a-z\\d-]+|рф|рус|онлайн|сайт|москва|дети|орг|ком"

/** С протоколом или без: `vk.com/ivanov`, `сайт.рф`. С путём – в любой зоне. Имя ящика перед «@» – не адрес сайта.
 * Приклеенное спереди (`url=`, `ivan+`) уходит вместе со ссылкой: иначе от почты остался бы обрывок. */
private val LINK = Regex(
    """(?iu)(https?://|www\.|t\.me/)\S*|""" +
        """(?<![\p{L}\d.@-])([\p{L}\d._%=&~'*+-]{0,100}[_%=&~'*+])?[a-zа-яё\d][a-zа-яё\d.-]{0,250}\.""" +
        """(\p{L}{2,24}(:\d{1,5})?(/|[?#]*(#!|[?#][^\s?#!.,;:)»"]))\S*|($ZONES)(?![\p{L}\d@-]|\.[\p{L}\d])(:\d{1,5})?([/?#]\S*)?)""",
)
private val AFTER_LINK = Regex("""\)[,.;:!?]*([а-яёА-ЯЁ]|$)""")

/** Ссылка целиком, с парными скобками внутри. Лишняя закрывающая, за которой идёт текст, – уже не она. */
private fun cutLinks(text: String): String = LINK.replace(text) { link ->
    var depth = 0
    val end = link.value.indices.firstOrNull { i ->
        when (link.value[i]) {
            '(' -> { depth++; false }
            ')' -> if (depth > 0) { depth--; false } else AFTER_LINK.matchesAt(link.value, i)
            else -> false
        }
    }
    "[ссылка]" + end?.let { cutLinks(link.value.substring(it)) }.orEmpty()
}

/** Вопрос без того, по чему можно узнать человека. Ссылки раньше почты: «@» бывает и внутри них. */
internal fun scrub(text: String): String =
    PRIVATE.fold(cutLinks(text.trim())) { s, (regex, stub) -> regex.replace(s, stub) }.replace(Regex("\\s+"), " ").take(300)
