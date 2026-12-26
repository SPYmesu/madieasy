package su.spyme.madieasy.server.assistant

import io.micrometer.core.instrument.MeterRegistry
import kotlinx.datetime.Clock
import kotlinx.datetime.Instant
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import org.slf4j.LoggerFactory
import su.spyme.madieasy.server.bot.GroupSchedules
import su.spyme.madieasy.server.kb.KnowledgeService
import su.spyme.madieasy.server.rollcall.GroupRef
import su.spyme.madieasy.server.service.MadiService
import su.spyme.madieasy.server.service.ScheduleSnapshot
import kotlin.time.Duration.Companion.minutes

/** Вопрос и всё, что о спрашивающем известно тому, кто его принёс: бот, inline или приложение. */
data class Ask(
    val text: String,
    /** Группа человека или беседы. */
    val group: GroupRef?,
    /** [Reply.dialog] прошлого ответа. */
    val dialog: Dialog? = null,
    /** Как выбрать группу там, где спросили, – HTML. */
    val groupHint: String = "Выберите группу.",
    /** Откуда вопрос – только для статистики. */
    val source: String,
    /** Нажали вариант ответа: вопрос, на который его предложили. */
    val choiceOf: String? = null,
    /** Обезличенный код спросившего – только для статистики. */
    val asker: String? = null,
    /** Ответ пока только показываем, пока человек набирает: в статистику вопрос не идёт. */
    val preview: Boolean = false,
)

/** Готовый ответ. [html] – разметка Telegram: простая или, если [rich], с таблицей и заголовком. */
class Reply(
    val html: String,
    val dialog: Dialog?,
    val rich: Boolean = false,
    /** Что открыть в приложении – параметр `startapp`. */
    val startParam: String? = null,
    val options: List<Option> = emptyList(),
    /** Ответить не вышло: группа не выбрана. */
    val needsGroup: Boolean = false,
    /** Вопрос понят, но такой группы, предмета или преподавателя нет. */
    val notFound: Boolean = false,
)

/** Вариант на выбор: [ask] присылают обратно как обычный вопрос. */
class Option(val text: String, val ask: String)

/**
 * Помощник: понимает вопрос и отвечает по расписанию или из базы знаний. Правила ([understand]) →
 * модель, если правилам не всё ясно, → варианты, если не уверена и она. О Telegram не знает и о
 * собеседнике ничего не помнит: разговор целиком в [Ask.dialog]. Вопросы с обезличенным
 * кодом спросившего идут в лог ([logQuestion]): по ним видно, чего помощник не знает.
 */
class Assistant(
    private val schedules: GroupSchedules,
    private val madi: MadiService,
    private val knowledge: KnowledgeService,
    weather: Weather,
    private val registry: MeterRegistry,
    private val embedder: Embedder? = null,
    private val snapshot: () -> ScheduleSnapshot? = { null },
    private val now: () -> Instant = { Clock.System.now() },
) {
    private val log = LoggerFactory.getLogger(Assistant::class.java)
    private val answers = Answers(schedules, madi, weather, snapshot, now)

    /** Примеры с векторами считаем один раз, при первом вопросе не по правилам. */
    private val examples: List<Pair<Intent, FloatArray>> by lazy {
        val e = embedder ?: return@lazy emptyList()
        loadExamples().flatMap { (intent, phrases) -> phrases.map { intent to e.document(it) } }
    }

    /** Поняли ли вопрос правила целиком – так inline отличает вопрос от имени группы, не трогая модель. */
    suspend fun recognizes(text: String, group: GroupRef?): Boolean =
        understand(text, known(group), today()).let { it.complete && it.intent != Intent.HELP && it.group == null && it.unknownGroup == null }

    suspend fun reply(ask: Ask): Reply {
        val trace = Trace()
        return respond(ask, trace).also { if (trace.by != null) logQuestion(ask, it, trace) }
    }

    /** Как нашли ответ – для статистики. */
    internal class Trace(var intent: String = "", var by: String? = null, var closeness: Double? = null, var entry: Int? = null)

    private suspend fun respond(ask: Ask, trace: Trace): Reply {
        val text = ask.text.trim().take(MAX_LENGTH)
        KB_OPTION.matchEntire(text)?.let { m ->
            val entry = knowledge.entry(m.groupValues[1].toInt())
            count(ask, trace, "KB", "option")
            trace.entry = entry?.id
            return if (entry == null) Reply("Этой записи больше нет в базе знаний.", ask.dialog) else answers.entry(entry, ask.dialog)
        }
        if (THANKS.matches(text)) return Reply("Пожалуйста!", ask.dialog)
        val dialog = ask.dialog?.takeIf { now() - it.at in ZERO..DIALOG_LIFETIME }
        val group = dialog?.group ?: ask.group
        val meaning = understand(text, known(group), today(), dialog).let { m ->
            when {
                // Полный вопрос после «расписание 2бАС2» – снова о своей группе, если она известна.
                m.standalone && ask.group != null && ask.group.name != group?.name -> understand(text, known(ask.group), today(), dialog?.copy(group = null))
                m.group == null || m.group.name == group?.name -> m
                // Спросили про другую группу – и предметы ищем её.
                else -> understand(text, known(m.group), today(), dialog)
            }
        }
        if (meaning.intent != null && meaning.complete) return answer(ask, trace, meaning, dialog, "rules")

        val matches = knowledge.ranked(text)
        val guess = guess(text, meaning)
        val best = matches.firstOrNull()
        trace.closeness = listOfNotNull(guess?.second, best?.closeness).maxOrNull()
        // Близость вопроса к примеру и к вопросу записи считает одна модель – их можно сравнивать.
        if (guess != null && guess.second >= SURE && guess.second >= (best?.closeness ?: 0.0)) {
            return answer(ask, trace, meaning.copy(intent = guess.first), dialog, "model")
        }
        if (embedder == null && meaning.intent != null && best == null) return answer(ask, trace, meaning, dialog, "rules")
        if (best != null && best.semantic && best.score >= KB_SURE) {
            count(ask, trace, "KB", "model")
            trace.entry = best.entry.id
            return answers.entry(best.entry, dialog)
        }
        count(ask, trace, "NONE", "none")
        return unsure(guess?.takeIf { it.second >= MAYBE }?.first ?: meaning.intent, matches.filter { !it.semantic || it.score >= KB_MAYBE })
            .let { (html, options) -> Reply(html, dialog, options = options) }
    }

    private suspend fun answer(ask: Ask, trace: Trace, meaning: Meaning, dialog: Dialog?, by: String): Reply {
        count(ask, trace, meaning.intent!!.name, by)
        return answers.answer(meaning, meaning.group ?: ask.group, ask.groupHint, dialog, ask.text)
    }

    private fun count(ask: Ask, trace: Trace, intent: String, by: String) {
        trace.intent = intent
        trace.by = by
        // Набранное, но не отправленное, – ещё не вопрос.
        if (!ask.preview) registry.counter("assistant_requests_total", "source", ask.source, "intent", intent, "by", by).increment()
    }

    private fun today() = now().toLocalDateTime(TimeZone.of("Europe/Moscow")).date

    /** Без справочников (МАДИ лежит, снимка нет) остаются слова, не связанные с группами и фамилиями. */
    private suspend fun known(group: GroupRef?) = Known(
        groups = runCatching { schedules.all() }.getOrDefault(emptyList()),
        teachers = answers.teachers().map { it.displayName },
        subjects = group?.let { runCatching { schedules.load(it, today()) }.getOrNull() }?.lessons.orEmpty().map { it.subject }.distinct(),
    )

    /** Самый похожий на [text] пример и близость к нему. */
    internal fun guess(text: String, meaning: Meaning): Pair<Intent, Double>? {
        val (v, examples) = runCatching { embedder?.query(text)?.let { it to examples } }.onFailure { log.warn("Модель помощника не ответила: ${it.javaClass.simpleName}") }.getOrNull() ?: return null
        return examples.groupBy({ it.first }, { (v dot it.second).toDouble() })
            // Правила поняли часть слов – их мнение прибавляет уверенности, но не решает.
            .map { (intent, near) -> intent to near.max() + if (intent == meaning.intent) RULE_BONUS else 0.0 }
            .maxByOrNull { it.second }
    }

    private fun unsure(intent: Intent?, matches: List<KnowledgeService.Match>): Pair<String, List<Option>> {
        val near = matches.take(3).map { Option(it.entry.question, "kb:${it.entry.id}") }
        val own = listOfNotNull(intent?.takeIf { it != Intent.HELP }).map { Option(it.example.replaceFirstChar(Char::uppercase), it.example) }
        return when {
            own.isEmpty() && near.isEmpty() -> "Не знаю ответа: в расписании и базе знаний такого нет. Спросите по-другому или выберите, что показать." to
                listOf(Intent.DAY, Intent.NEXT, Intent.HELP).map { Option(it.example.replaceFirstChar(Char::uppercase), it.example) }
            else -> "Не уверен, что понял. Может быть, вы про это?" to own + near
        }
    }

    internal companion object {
        val DIALOG_LIFETIME = 15.minutes
        private val ZERO = 0.minutes
        private const val MAX_LENGTH = 300
        private val KB_OPTION = Regex("kb:(\\d{1,9})")

        private val THANKS = Regex("(спасибо|спс|пасиб\\p{L}*|благодарю|ок|окей|понял|поняла|ясно)[\\s.!)]*", RegexOption.IGNORE_CASE)

        // Пороги подобраны на вопросах с известными ответами: AssistantTest и knowledgeEval.
        private const val SURE = 0.48
        private const val MAYBE = 0.4
        private const val RULE_BONUS = 0.05
        private const val KB_SURE = 0.5
        private const val KB_MAYBE = 0.36

        /** `examples.txt`: раздел `[ИНТЕНТ]`, под ним фразы построчно. */
        fun loadExamples(): Map<Intent, List<String>> {
            val out = LinkedHashMap<Intent, MutableList<String>>()
            var current: MutableList<String>? = null
            Assistant::class.java.getResourceAsStream("/assistant/examples.txt")!!.bufferedReader().forEachLine { raw ->
                val line = raw.trim()
                when {
                    line.isEmpty() || line.startsWith("#") -> Unit
                    line.startsWith("[") -> current = out.getOrPut(Intent.valueOf(line.trim('[', ']'))) { mutableListOf() }
                    else -> checkNotNull(current) { "фраза до первого раздела" } += line
                }
            }
            return out
        }
    }
}
