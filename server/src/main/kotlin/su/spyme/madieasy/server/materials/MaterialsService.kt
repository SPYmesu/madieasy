package su.spyme.madieasy.server.materials

import kotlinx.datetime.LocalDate
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.slf4j.LoggerFactory
import su.spyme.madieasy.data.model.Retake
import java.io.File
import kotlin.concurrent.Volatile

/** Документ каталога, как его пишет `tools/madi-materials/build.py`. */
@Serializable
data class Material(
    val id: String,
    val title: String,
    val kafedra: String,
    val section: String,
    val ext: String,
    val size: Long,
    val date: String? = null,
    /** Адрес оригинала на сайте МАДИ. */
    val source: String,
    val page: String = "",
    /** Начало текста документа — только для поиска, клиенту не отдаётся. */
    val text: String = "",
)

@Serializable
data class MaterialHit(
    val id: String,
    val title: String,
    val kafedra: String,
    val section: String,
    val ext: String,
    val size: Long,
    val date: String? = null,
    val source: String,
)

@Serializable
data class KafedraCount(val kafedra: String, val count: Int)

/** `retakes.json` есть, но не читается или не разбирается. */
class RetakesUnavailableException : RuntimeException("retakes.json не читается")

/**
 * «Материалы МАДИ»: методички, лабораторные, вопросы к сессии, графики
 * пересдач — копия с сайта университета, собранная `tools/madi-materials`.
 * Реплика без каталога [dir] пересылает запросы на
 * экземпляр, у которого он есть (см. `materialsRoutes`).
 */
class MaterialsService(private val dir: File?) {

    private val log = LoggerFactory.getLogger(MaterialsService::class.java)

    private class Entry(val doc: Material, val title: String, val meta: String, val text: String)

    private val entries: List<Entry>
    private val subjects: Map<String, List<String>>
    private val json = Json { ignoreUnknownKeys = true }

    /** Разобранные пересдачи для файла с временем изменения [mtime]; [list] = null – файл не разобрался. */
    private class RetakesState(val mtime: Long, val list: List<Retake>?)

    @Volatile
    private var retakesState: RetakesState? = null

    init {
        fun <T> read(name: String, parse: (String) -> T, empty: T): T =
            dir?.let { File(it, name) }?.takeIf { it.isFile }
                ?.let { f -> runCatching { parse(f.readText()) }.onFailure { log.warn("Материалы: не прочитал $f: ${it.message}") }.getOrNull() }
                ?: empty
        entries = read("index.json", { json.decodeFromString<List<Material>>(it) }, emptyList()).map {
            Entry(it.copy(text = ""), norm(it.title), norm("${it.kafedra} ${it.section}"), norm(it.text))
        }
        subjects = read("subjects.json", { json.decodeFromString<Map<String, List<String>>>(it) }, emptyMap())
        if (dir != null) log.info("Материалы: ${entries.size} документов, ${runCatching { loadRetakes().size }.getOrDefault(0)} строк пересдач из $dir")
    }

    /**
     * Файл перечитывается только при смене mtime: битый не разбирается и не логируется на каждый запрос.
     * Нет файла – пустой список (данных пока нет); файл есть, но не читается – [RetakesUnavailableException].
     */
    private fun loadRetakes(): List<Retake> {
        val f = dir?.let { File(it, "retakes.json") }?.takeIf { it.isFile } ?: return emptyList()
        val mtime = f.lastModified()
        retakesState?.takeIf { it.mtime == mtime }?.let { return it.list ?: throw RetakesUnavailableException() }
        // Ошибка чтения (права, файл в записи) не запоминается: mtime при её исправлении может не смениться.
        val text = runCatching { f.readText() }.getOrElse {
            log.warn("Материалы: не прочитал $f: ${it.message}")
            throw RetakesUnavailableException()
        }
        val list = runCatching { json.decodeFromString<List<Retake>>(text) }
            .onFailure { log.warn("Материалы: не разобрал $f: ${it.message}") }.getOrNull()
        retakesState = RetakesState(mtime, list)
        return list ?: throw RetakesUnavailableException()
    }

    /** Есть ли свой каталог; без него запросы уходят на другой экземпляр. */
    val available: Boolean get() = entries.isNotEmpty()

    /**
     * Все слова запроса должны найтись в названии, кафедре, разделе или тексте;
     * выше — совпадения в названии, потом в кафедре и разделе. Пустой запрос с
     * [kafedra] — все документы кафедры, без неё — ничего (экран показывает кафедры).
     */
    fun search(query: String, kafedra: String? = null, limit: Int = 60): List<MaterialHit> {
        // Вместо морфологии отрезаем окончание у длинных слов – «удельного
        // сопротивления» находит «удельное сопротивление»; словарь — если этого не хватит.
        val words = norm(query).split(' ').filter { it.length >= 2 }.map { if (it.length >= 6) it.dropLast(2) else it }
        val pool = if (kafedra.isNullOrBlank()) entries else entries.filter { it.doc.kafedra == kafedra }
        if (words.isEmpty()) {
            return if (kafedra.isNullOrBlank()) emptyList()
            // Сначала свежие: вопросы и графики прошлых лет студенту нужны реже.
            // ponytail: потолок с запасом на самую большую кафедру; станет мал – постраничная выдача.
            else pool.sortedWith(compareByDescending<Entry> { it.doc.date.orEmpty() }.thenBy { it.doc.title })
                .take(KAFEDRA_LIMIT).map { it.hit() }
        }
        return pool.mapNotNull { e ->
            var score = 0
            for (w in words) {
                score += when {
                    w in e.title -> 3
                    w in e.meta -> 2
                    w in e.text -> 1
                    else -> return@mapNotNull null
                }
            }
            e to score
        }
            .sortedWith(compareByDescending<Pair<Entry, Int>> { it.second }.thenByDescending { it.first.doc.date.orEmpty() })
            .take(limit)
            .map { it.first.hit() }
    }

    fun kafedras(): List<KafedraCount> =
        entries.filter { it.doc.kafedra.isNotEmpty() }.groupingBy { it.doc.kafedra }.eachCount()
            .map { (k, n) -> KafedraCount(k, n) }.sortedBy { it.kafedra }

    /** Кафедры предмета из расписания (по справочнику МАДИ «Дисциплины кафедр»), у которых есть материалы. */
    fun kafedrasOf(subject: String): List<KafedraCount> {
        val names = subjects[key(subject)].orEmpty()
        return kafedras().filter { it.kafedra in names }
    }

    fun document(id: String): Pair<Material, File>? {
        val doc = entries.firstOrNull { it.doc.id == id }?.doc ?: return null
        val file = File(dir, "files/${doc.id}.${doc.ext}").takeIf { it.isFile } ?: return null
        return doc to file
    }

    /** Пересдачи группы или преподавателя с датами не раньше [today]; прошедшие даты строки отбрасываются. */
    fun retakes(group: String?, teacher: String?, today: LocalDate): List<Retake> {
        val from = today.toString()
        val g = group?.let(::key)?.takeIf { it.isNotEmpty() }
        val t = teacher?.let(::key)?.takeIf { it.isNotEmpty() }
        if (g == null && t == null) return emptyList()
        return loadRetakes().asSequence()
            .filter { r -> (g == null || r.groups.any { key(it) == g }) && (t == null || key(r.teacher) == t) }
            .mapNotNull { r -> r.dates.filter { it >= from }.takeIf { it.isNotEmpty() }?.let { r.copy(dates = it) } }
            // Одна пересдача бывает и в графике кафедры, и в сводном графике факультета.
            .distinctBy { listOf(it.discipline, it.teacher, it.groups, it.dates, it.time, it.room) }
            .sortedWith(compareBy({ it.dates.first() }, { it.time }))
            .toList()
    }

    private fun Entry.hit() = MaterialHit(doc.id, doc.title, doc.kafedra, doc.section, doc.ext, doc.size, doc.date, doc.source)

    internal companion object {
        /** Документов кафедры без поискового запроса: прежние 240 резали большие кафедры. */
        const val KAFEDRA_LIMIT = 2000

        /** Нижний регистр, «ё» как «е», всё кроме букв и цифр — пробел. */
        fun norm(s: String): String =
            s.lowercase().replace('ё', 'е').replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()

        /** Ключ сравнения имён: как `norm` в build.py — без пробелов и знаков. */
        fun key(s: String): String = norm(s).replace(" ", "")
    }
}
