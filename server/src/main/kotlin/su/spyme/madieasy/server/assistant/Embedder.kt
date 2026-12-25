package su.spyme.madieasy.server.assistant

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import org.slf4j.LoggerFactory
import java.io.File
import java.nio.LongBuffer

/** Текст → нормированный вектор смысла; близость двух текстов – скалярное произведение ([dot]). */
interface Embedder {
    /** Вопрос человека. */
    fun query(text: String): FloatArray

    /** То, с чем вопрос сравнивают: запись базы знаний, пример фразы. */
    fun document(text: String): FloatArray
}

infix fun FloatArray.dot(other: FloatArray): Float {
    var sum = 0f
    for (i in indices) sum += this[i] * other[i]
    return sum
}

/**
 * Модель rubert-mini-frida (MIT) в ONNX, см. `tools/assistant-model`. Считает на своём процессоре,
 * тексты никуда не уходят. Сессия потокобезопасна.
 */
class OnnxEmbedder private constructor(private val session: OrtSession, private val tokenizer: WordPiece) : Embedder {

    override fun query(text: String) = embed("search_query: $text")

    override fun document(text: String) = embed("search_document: $text")

    private fun embed(text: String): FloatArray {
        val env = OrtEnvironment.getEnvironment()
        val ids = tokenizer.encode(text, MAX_TOKENS)
        val shape = longArrayOf(1, ids.size.toLong())
        OnnxTensor.createTensor(env, LongBuffer.wrap(ids), shape).use { input ->
            OnnxTensor.createTensor(env, LongBuffer.wrap(LongArray(ids.size) { 1 }), shape).use { mask ->
                session.run(mapOf("input_ids" to input, "attention_mask" to mask)).use { result ->
                    @Suppress("UNCHECKED_CAST")
                    return (result[0].value as Array<FloatArray>)[0]
                }
            }
        }
    }

    companion object {
        private const val MAX_TOKENS = 256
        private val log = LoggerFactory.getLogger(OnnxEmbedder::class.java)

        /** `null` – модели в [dir] нет или она не загрузилась: помощник и поиск работают без неё. */
        fun load(dir: File?): OnnxEmbedder? {
            val model = dir?.let { File(it, "model.int8.onnx") }?.takeIf { it.isFile } ?: return null
            // Throwable: на неподходящей системе нативная библиотека падает с UnsatisfiedLinkError.
            return try {
                val options = OrtSession.SessionOptions().apply {
                    // Модель отвечает за миллисекунды; лишние потоки и запас памяти нужнее самому серверу.
                    setIntraOpNumThreads(1)
                    setCPUArenaAllocator(false)
                    setMemoryPatternOptimization(false)
                }
                val words = WordPiece(File(dir, "vocab.txt").readLines())
                val session = options.use { OrtEnvironment.getEnvironment().createSession(model.path, it) }
                try {
                    OnnxEmbedder(session, words).also { it.query("проверка") }
                } catch (e: Throwable) {
                    session.close()
                    throw e
                }
            } catch (e: Throwable) {
                log.warn("Модель помощника не загрузилась: ${e.message}")
                null
            }
        }
    }
}

/** Разбиение текста на части слов по словарю BERT (с учётом регистра), как `BertTokenizer`. */
internal class WordPiece(vocab: List<String>) {

    private val ids = HashMap<String, Long>(vocab.size * 2).apply { vocab.forEachIndexed { i, t -> put(t, i.toLong()) } }
    private val unknown = ids.getValue("[UNK]")
    private val start = ids.getValue("[CLS]")
    private val end = ids.getValue("[SEP]")

    fun encode(text: String, limit: Int): LongArray {
        val out = ArrayList<Long>()
        for (word in words(text)) {
            out += pieces(word)
            if (out.size >= limit - 2) break
        }
        return longArrayOf(start) + out.take(limit - 2) + end
    }

    private fun words(text: String): List<String> = buildList {
        val word = StringBuilder()
        fun flush() { if (word.isNotEmpty()) { add(word.toString()); word.clear() } }
        for (c in text) when {
            c.isWhitespace() -> flush()
            c.isISOControl() || Character.getType(c) == Character.FORMAT.toInt() -> Unit
            isPunctuation(c) -> { flush(); add(c.toString()) }
            else -> word.append(c)
        }
        flush()
    }

    // Все не буквенно-цифровые символы ASCII BERT считает знаками, даже «$» и «+».
    private fun isPunctuation(c: Char) = if (c.code < 128) !c.isLetterOrDigit() else when (Character.getType(c).toByte()) {
        Character.CONNECTOR_PUNCTUATION, Character.DASH_PUNCTUATION, Character.START_PUNCTUATION, Character.END_PUNCTUATION,
        Character.INITIAL_QUOTE_PUNCTUATION, Character.FINAL_QUOTE_PUNCTUATION, Character.OTHER_PUNCTUATION -> true
        else -> false
    }

    private fun pieces(word: String): List<Long> {
        if (word.length > 100) return listOf(unknown)
        val out = ArrayList<Long>()
        var from = 0
        while (from < word.length) {
            var to = word.length
            var id: Long? = null
            while (to > from) {
                id = ids[(if (from > 0) "##" else "") + word.substring(from, to)]
                if (id != null) break
                to--
            }
            out += id ?: return listOf(unknown)
            from = to
        }
        return out
    }
}
