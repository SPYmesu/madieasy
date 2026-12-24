package su.spyme.madieasy.server.tools

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import su.spyme.madieasy.server.assistant.OnnxEmbedder
import su.spyme.madieasy.server.kb.KnowledgeService
import java.io.File
import kotlin.time.measureTime
import kotlin.time.measureTimedValue

@Serializable
private class EvalQuestion(val q: String, val ids: List<Int>, val kind: String)

/**
 * Сравнивает поиск по базе знаний без модели и с ней на вопросах с известными ответами, заодно –
 * память процесса и время ответа. Перед сменой модели или весов в [KnowledgeService]:
 * `./gradlew :server:knowledgeEval -Pkb=<каталог с kb.jsonl и eval.jsonl> -PassistantModel=<каталог модели>`.
 */
fun main(args: Array<String>) {
    val dir = File(args[0])
    val json = Json { ignoreUnknownKeys = true }
    val questions = File(dir, "eval.jsonl").readLines().filter { it.isNotBlank() }.map { json.decodeFromString<EvalQuestion>(it) }
    val known = questions.filter { it.ids.isNotEmpty() }
    val kb = KnowledgeService(dir)

    fun report(name: String) {
        val places = known.map { q -> kb.search(q.q).indexOfFirst { it.id in q.ids } }
        fun share(n: Int) = "%.3f".format(places.count { it in 0 until n } / known.size.toDouble())
        println("$name: первой ${share(1)}, среди трёх ${share(3)}, среди пяти ${share(5)}; памяти ${memoryMb()} МБ")
    }
    report("Слова")

    val embedder = checkNotNull(OnnxEmbedder.load(File(args[1]))) { "модель не загрузилась" }
    println("Модель загружена, памяти ${memoryMb()} МБ")
    println("Вектора базы: ${measureTime { kb.index(embedder) }}")
    report("Слова и смысл")
    val times = questions.map { q -> measureTimedValue { kb.search(q.q) }.duration }.sorted()
    println("Поиск: половина быстрее ${times[times.size / 2]}, 95 % быстрее ${times[times.size * 95 / 100]}")
    for (kind in listOf("есть ответ", "нет ответа")) {
        val best = questions.filter { it.ids.isEmpty() == (kind == "нет ответа") }.map { kb.ranked(it.q).firstOrNull()?.score ?: 0.0 }.sorted()
        println("Лучшая оценка, $kind: " + if (best.isEmpty()) "нет примеров" else listOf(10, 50, 90).joinToString { p -> "p$p=%.2f".format(best[best.size * p / 100]) })
    }
}

/** Память процесса вместе с нативной (Linux); на других системах – только куча. */
private fun memoryMb(): Long {
    System.gc()
    val rss = File("/proc/self/status").takeIf { it.isFile }?.readLines()?.firstOrNull { it.startsWith("VmRSS") }
    return rss?.filter { it.isDigit() }?.toLong()?.div(1024) ?: Runtime.getRuntime().run { (totalMemory() - freeMemory()) / 1024 / 1024 }
}
