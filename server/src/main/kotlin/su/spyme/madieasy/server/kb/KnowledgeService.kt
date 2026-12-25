package su.spyme.madieasy.server.kb

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.slf4j.LoggerFactory
import su.spyme.madieasy.server.assistant.Embedder
import su.spyme.madieasy.server.assistant.dot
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
 * Когда готовы вектора ([index]), к словам добавляется близость по смыслу. Помощник бота
 * берёт готовый ответ отсюда же, через [ranked].
 */
class KnowledgeService(dir: File?) {

    private val log = LoggerFactory.getLogger(KnowledgeService::class.java)

    /**
     * Запись, итоговая оценка для порядка и близость самого вопроса к вопросу записи. Не [semantic] –
     * вектора ещё не готовы: [score] – баллы BM25 в другой шкале, [closeness] – 0.
     */
    class Match(val entry: KbEntry, val score: Double, val closeness: Double, val semantic: Boolean)

    /** Вектора вопроса и вопроса с ответом на каждую запись [docs]. */
    private class Vectors(val embedder: Embedder, val question: List<FloatArray>, val whole: List<FloatArray>)

    @Volatile
    private var vectors: Vectors? = null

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

    /** Считает вектора записей – десятки секунд, поэтому в фоне; до конца счёта ищет один BM25. */
    fun index(embedder: Embedder) {
        if (!available) return
        val question = docs.map { embedder.document(it.entry.question) }
        val whole = docs.map { embedder.document(it.entry.question + "\n" + plain(it.entry.answer)) }
        vectors = Vectors(embedder, question, whole)
        log.info("База знаний: поиск по смыслу готов")
    }

    fun entry(id: Int): KbEntry? = byId[id]

    fun categories(): List<KbCategory> =
        docs.groupingBy { it.entry.category }.eachCount().map { KbCategory(it.key, it.value) }.sortedByDescending { it.count }

    /**
     * Пустой запрос – вся категория или, без неё, свежие вопросы. Иначе – лучшие по словам и смыслу.
     */
    fun search(query: String, category: String? = null, limit: Int = 20, exclude: Int? = null): List<KbEntry> {
        val pool = docs.indices.filter { i ->
            docs[i].entry.let { (category.isNullOrBlank() || it.category == category) && it.id != exclude }
        }
        if (queryTerms(query).isEmpty()) {
            val recent = pool.map { docs[it].entry }.sortedByDescending { it.date }
            // Категорию – целиком, но с потолком: длинный список всё равно никто не листает.
            return recent.take(if (category.isNullOrBlank()) limit else CATEGORY_LIMIT)
        }
        return ranked(query, pool).take(limit).map { it.entry }
    }

    /**
     * Записи под [query], лучшие первыми. По словам – не слабее трети лучшей: дальше совпадения по
     * одному частому слову; по смыслу – не дальше [MIN_CLOSE] и не слишком позади лучшей. Веса подобраны на наборе вопросов с
     * известными ответами: BM25 ставит верную запись первой в 39 % случаев, вместе со смыслом – в 79 %.
     */
    fun ranked(query: String, pool: List<Int> = docs.indices.toList()): List<Match> {
        val terms = queryTerms(query)
        val words = pool.map { bm25(docs[it], terms) }
        val best = words.maxOrNull() ?: return emptyList()
        val v = vectors
        // Сбой модели не должен ронять поиск: остаются слова.
        val q = v?.runCatching { embedder.query(query) }?.onFailure { log.warn("База знаний: модель не ответила: ${it.javaClass.simpleName}") }?.getOrNull()
        val question = pool.map { i -> if (q == null) 0.0 else (v.question[i] dot q).toDouble() }
        val meaning = pool.mapIndexed { n, i -> if (q == null) 0.0 else (question[n] + (v.whole[i] dot q)) / 2 }
        val closeEnough = maxOf(MIN_CLOSE, (meaning.maxOrNull() ?: 0.0) * 0.6)
        return pool.indices.filter { n -> (words[n] > 0 && words[n] >= best / 3) || meaning[n] >= closeEnough }
            .map { n ->
                val score = if (q == null) words[n] else meaning[n] + WORDS_WEIGHT * minOf(words[n] / WORDS_SCALE, 1.5)
                Match(docs[pool[n]].entry, score, question[n], semantic = q != null)
            }
            .sortedByDescending { it.score }
    }

    private fun bm25(d: Doc, terms: Map<String, Double>): Double = terms.entries.sumOf { (t, weight) ->
        val f = d.tf[t] ?: return@sumOf 0.0
        weight * idf.getValue(t) * f * (K1 + 1) / (f + K1 * (1 - B + B * d.len / avgLen))
    }

    internal companion object {
        private const val K1 = 1.2
        private const val B = 0.75
        private const val CATEGORY_LIMIT = 300

        private const val MIN_CLOSE = 0.26
        private const val WORDS_WEIGHT = 0.08

        /** Хорошее совпадение по словам в нашей базе – 10–15 баллов BM25. */
        private const val WORDS_SCALE = 12.0

        /**
         * Основа слова – первые 5 букв: «экзамена» и «экзамены», «преподу» и
         * «преподавателю» совпадают. ponytail: обрезка вместо морфологии; путает
         * редкие пары («пересдача» и «переселение»), Snowball-стеммер – если будет мешать.
         */
        fun stem(w: String) = if (w.length > 5) w.take(5) else w

        /** `[текст](адрес)` → текст: адреса ссылок (`kb-links.js` в webapp) не должны находиться поиском. */
        val LINK = Regex("""\[([^\]\n]+)]\((#/[^)\s]*|https://[^)\s]+)\)""")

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
