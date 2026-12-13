package su.spyme.madieasy.server.kb

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.slf4j.LoggerFactory
import su.spyme.madieasy.server.materials.MaterialsService
import java.io.File
import kotlin.math.ln

/** Вопрос с ответом из `kb.jsonl` (собран из чата студентов). */
@Serializable
data class KbEntry(
    val id: Int,
    val date: String,
    val category: String,
    val question: String,
    val answer: String,
)

@Serializable
private data class KbLine(@SerialName("post_id") val id: Int, val date: String, val category: String, val question: String, val answer: String)

@Serializable
data class KbCategory(val category: String, val count: Int)

/**
 * База знаний: вопросы студентов с ответами. Лежит в каталоге материалов
 * (`MATERIALS_DIR/kb.jsonl`). Поиск – BM25 по вопросу и ответу: слова запроса не
 * обязаны найтись все, выше записи с редкими словами запроса в вопросе.
 * Тот же [search] потом даст выдержки для модели, отвечающей сразу.
 */
class KnowledgeService(dir: File?) {

    private val log = LoggerFactory.getLogger(KnowledgeService::class.java)

    private class Doc(val entry: KbEntry, val tf: Map<String, Int>, val len: Int)

    private val docs: List<Doc>
    private val byId: Map<Int, KbEntry>
    private val idf: Map<String, Double>
    private val avgLen: Double

    init {
        val json = Json { ignoreUnknownKeys = true }
        val file = dir?.let { File(it, "kb.jsonl") }?.takeIf { it.isFile }
        // Построчно: одна битая запись не должна выключать всю базу.
        val lines = runCatching { file?.readLines().orEmpty() }
            .onFailure { log.warn("База знаний: не прочитал $file: ${it.message}") }.getOrDefault(emptyList())
            .filter { it.isNotBlank() }
        val entries = lines.mapNotNull { line ->
            runCatching { json.decodeFromString<KbLine>(line) }.getOrNull()
                ?.let { KbEntry(it.id, it.date, it.category, it.question, it.answer) }
        }
        if (entries.size < lines.size) log.warn("База знаний: пропустил ${lines.size - entries.size} битых строк в $file")
        docs = entries.map { e ->
            // Вопрос весит вдвое больше ответа: BM25F на двух полях, сведённых в одно.
            val terms = tokens(e.question).let { it + it } + tokens(plain(e.answer))
            Doc(e, terms.groupingBy { it }.eachCount(), terms.size)
        }
        byId = entries.associateBy { it.id }
        avgLen = docs.map { it.len }.average().takeIf { !it.isNaN() } ?: 1.0
        val df = docs.flatMap { it.tf.keys }.groupingBy { it }.eachCount()
        idf = df.mapValues { (_, n) -> ln(1 + (docs.size - n + 0.5) / (n + 0.5)) }
        if (file != null) log.info("База знаний: ${docs.size} вопросов из $file")
    }

    val available: Boolean get() = docs.isNotEmpty()

    fun entry(id: Int): KbEntry? = byId[id]

    fun categories(): List<KbCategory> =
        docs.groupingBy { it.entry.category }.eachCount().map { KbCategory(it.key, it.value) }.sortedByDescending { it.count }

    /**
     * Пустой запрос – вся категория или, без неё, свежие вопросы. Иначе –
     * лучшие по BM25; хвост слабее трети лучшего отрезаем: там совпадения
     * по одному частому слову.
     */
    fun search(query: String, category: String? = null, limit: Int = 20, exclude: Int? = null): List<KbEntry> {
        val pool = docs.filter { (category.isNullOrBlank() || it.entry.category == category) && it.entry.id != exclude }
        val terms = queryTerms(query)
        if (terms.isEmpty()) {
            val recent = pool.sortedByDescending { it.entry.date }.map { it.entry }
            // Категорию – целиком, но с потолком: длинный список всё равно никто не листает.
            return recent.take(if (category.isNullOrBlank()) limit else CATEGORY_LIMIT)
        }
        val scored = pool.map { d ->
            d to terms.entries.sumOf { (t, weight) ->
                val f = d.tf[t] ?: return@sumOf 0.0
                weight * idf.getValue(t) * f * (K1 + 1) / (f + K1 * (1 - B + B * d.len / avgLen))
            }
        }.filter { it.second > 0 }.sortedByDescending { it.second }
        val best = scored.firstOrNull()?.second ?: return emptyList()
        return scored.takeWhile { it.second >= best / 3 }.take(limit).map { it.first.entry }
    }

    internal companion object {
        private const val K1 = 1.2
        private const val B = 0.75
        private const val CATEGORY_LIMIT = 300

        /**
         * Основа слова – первые 5 букв: «экзамена» и «экзамены», «преподу» и
         * «преподавателю» совпадают. ponytail: обрезка вместо морфологии; путает
         * редкие пары («пересдача» и «переселение»), Snowball-стеммер – если будет мешать.
         */
        fun stem(w: String) = if (w.length > 5) w.take(5) else w

        /** `[текст](адрес)` → текст: адреса ссылок (`kb-links.js` в webapp) не должны находиться поиском. */
        private val LINK = Regex("""\[([^\]\n]+)]\((#/[^)\s]*|https://[^)\s]+)\)""")

        fun plain(answer: String) = answer.replace(LINK, "$1")

        fun tokens(s: String): List<String> =
            MaterialsService.norm(s).split(' ').filter { it.length >= 2 && it !in STOP }.map(::stem)

        /**
         * Основы слов запроса → вес. Расшифровка сокращения весит вдвое (на все её слова): «стипуха»
         * – это тема вопроса, а не служебное «дадут» рядом с ней.
         */
        fun queryTerms(q: String): Map<String, Double> {
            val words = MaterialsService.norm(q).split(' ').filter { it.length >= 2 && it !in STOP }
            val terms = words.associate { stem(it) to 1.0 }.toMutableMap()
            for (w in words) for ((short, full) in SLANG) {
                if (w.startsWith(short) && w.length <= short.length + 3) full.split(' ').let { parts -> parts.forEach { terms.merge(stem(it), 2.0 / parts.size, ::maxOf) } }
            }
            return terms
        }

        /** Сокращение (начало слова, дальше не больше трёх букв окончания) → как его пишут в ответах. */
        private val SLANG = mapOf(
            "военк" to "военная кафедра",
            "вуц" to "военный учебный центр",
            "общаг" to "общежитие",
            "стипух" to "стипендия",
            "стипа" to "стипендия",
            "лаб" to "лабораторная",
            "матан" to "математический анализ",
            "вышмат" to "высшая математика",
            "начерт" to "начертательная геометрия",
            "физр" to "физкультура",
            "зачетк" to "зачетная книжка",
            "студак" to "студенческий билет",
            "студб" to "студенческий билет",
            "хвост" to "задолженность долг",
            "академ" to "академический отпуск",
            "курсач" to "курсовая работа",
        )

        /** Служебные слова: в вопросах они почти везде и только шумят. */
        private val STOP = setOf(
            "как", "что", "где", "когда", "ли", "или", "и", "в", "во", "на", "по", "за", "из", "от", "до", "для", "при",
            "не", "но", "а", "же", "бы", "то", "это", "так", "ну", "уже", "еще", "есть", "можно", "нужно", "надо",
            "его", "ее", "их", "мне", "меня", "я", "ты", "вы", "мы", "он", "она", "они", "у", "о", "об", "с", "со",
            "к", "ко", "если", "чтобы", "какой", "какая", "какие", "каком", "кто", "почему", "зачем", "сколько",
            "который", "которые", "там", "тут", "все", "вообще", "просто", "очень", "быть", "будет", "был",
        )
    }
}
