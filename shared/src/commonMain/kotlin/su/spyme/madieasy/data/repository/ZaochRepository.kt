package su.spyme.madieasy.data.repository

import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.withLock
import kotlinx.datetime.Clock
import kotlinx.datetime.TimeZone
import kotlinx.datetime.todayIn
import su.spyme.madieasy.data.model.ZaochIndex
import su.spyme.madieasy.data.model.ZaochLesson
import su.spyme.madieasy.data.model.ZaochTable
import su.spyme.madieasy.data.model.ScheduleSubject
import su.spyme.madieasy.data.model.mergeTeachers
import su.spyme.madieasy.data.model.parseZaochLessons
import kotlin.time.Duration.Companion.seconds

/**
 * Отдаёт заочное расписание из статики нашего сервера
 * (каталог `/assets/generated/zaoch/`, генерит tools/zaoch-scraper).
 * Индекс и файлы таблиц по секции+периоду кэшируются в памяти на время
 * жизни процесса — заочка меняется посеместрово, чаще перечитывать незачем.
 */
class ZaochRepository(
    private val client: HttpClient,
    baseUrl: String,
) {
    private val origin = baseUrl.trimEnd('/')
    private val base = "$origin/assets/generated/zaoch"
    // Парсим тело как текст, а не через .body<T>(): статика отдаётся с
    // Content-Type text/html, и ContentNegotiation на неё не срабатывает.

    private val mutex = Mutex()
    private var index: ZaochIndex? = null
    private val tables = mutableMapOf<String, Map<String, ZaochTable>>()
    private var fullNames: Map<String, String>? = null
    // Свой замок: запрос ФИО держит его до ответа, и висящий не должен задерживать индекс.
    private val fullNamesMutex = Mutex()

    // Что «Обновить» велело перечитать. Прежнее остаётся в памяти, пока не придёт новое:
    // без сети иначе пропали бы и пары, и заочные группы в списке выбора.
    private val reload = mutableSetOf<String>()

    suspend fun getIndex(): ZaochIndex = mutex.withLock {
        index?.takeUnless { reload.remove(INDEX) } ?: repoJson.decodeFromString<ZaochIndex>(
            client.get("$base/index.json").bodyAsText()
        ).also { index = it }
    }

    /**
     * Полные ФИО преподавателей с madi.ru: ключ `normalizeTeacherKey` → ФИО.
     * Неудачный запрос не запоминаем — спросим при следующем списке.
     */
    suspend fun getTeacherFullNames(): Map<String, String> = fullNamesMutex.withLock {
        fullNames ?: repoJson.decodeFromString<Map<String, String>>(
            client.get("$origin/api/teachers/full-names").bodyAsText()
        ).also { fullNames = it }
    }

    // Номер обновления: ответ, запрошенный до invalidate(), в память не кладётся.
    private var generation = 0

    /** Следующее чтение индекса и таблиц сходит в сеть, а не отдаст память. */
    suspend fun invalidate(): Unit = mutex.withLock {
        reload += tables.keys
        reload += INDEX
        generation++
    }

    /** Все таблицы секции за период: ключ (группа/препод) → таблица. */
    suspend fun getTables(section: String, period: String): Map<String, ZaochTable> {
        val key = "${section}_$period"
        val gen = mutex.withLock {
            if (!reload.remove(key)) tables[key]?.let { return it }
            generation
        }
        val loaded: Map<String, ZaochTable> =
            repoJson.decodeFromString(client.get("$base/$key.json").bodyAsText())
        mutex.withLock { if (generation == gen) tables[key] = loaded }
        return loaded
    }

    /**
     * Уникальные ключи секций по обоим периодам (для списков выбора). Ключ может
     * быть только в сессионной секции, поэтому к основной добавляются неустаревшие остальные.
     */
    private suspend fun keysOf(sections: List<String>): List<String> {
        val index = getIndex()
        val today = su.spyme.madieasy.data.model.madiToday()
        // Основная секция – всегда: пока новый год не выложен, список выбора не пустеет.
        return sections.filterIndexed { i, s -> i == 0 || !index.isStale(s, today) }
            .flatMap { index.sections[it]?.periods?.values?.flatten().orEmpty() }
            .distinct()
            .sortedBy { su.spyme.madieasy.data.model.ruSortKey(it) }
    }

    /** Заочные группы (секции 17 и 18). */
    suspend fun getGroupKeys(): List<String> = keysOf(ZAOCH_GROUP_SECTIONS)

    /** Заочные преподаватели (секции 15 и 16). */
    suspend fun getTeacherKeys(): List<String> = keysOf(ZAOCH_TEACHER_SECTIONS)

    /**
     * Все заочные пары ключа по указанным секциям и обоим периодам.
     * Секции за прошлый учебный год пропускаются целиком.
     */
    suspend fun getLessons(sections: List<String>, key: String): List<ZaochLesson> {
        val index = getIndex()
        val today = su.spyme.madieasy.data.model.madiToday()
        val out = mutableListOf<ZaochLesson>()
        for (section in sections) for (period in listOf("1", "2")) {
            if (index.isStale(section, today)) continue
            val table = getTables(section, period)[key] ?: continue
            out += parseZaochLessons(table, isExam = section in EXAM_SECTIONS)
        }
        return out
    }

    companion object {
        private const val INDEX = "index"
        // 17 — занятия групп, 18 — сессии групп; 15/16 — то же для преподавателей.
        val ZAOCH_GROUP_SECTIONS = listOf("17", "18")
        val ZAOCH_TEACHER_SECTIONS = listOf("15", "16")
        // Экзаменационные (сессионные) секции — помечаем пары как экзамены.
        val EXAM_SECTIONS = setOf("18", "16")
    }
}

/**
 * Единый список преподавателей: очные из МАДИ (без них — ошибка), заочные и
 * полные ФИО с нашего сервера — по возможности. Сервер лежит — список тот же,
 * только без заочных и с короткими именами.
 */
suspend fun loadAllTeachers(
    teachers: TeacherRepository,
    zaoch: ZaochRepository,
    // Короткая ссылка: необязательные источники ждутся не дольше 5 с – висящий (а не упавший)
    // не должен съесть общий таймаут ссылки и увести в поиск.
    forShareLink: Boolean = false,
    // Ссылке на заочного (по хешу) хватит заочного индекса, даже если справочник МАДИ лёг.
    fullTimeOptional: Boolean = false,
): List<ScheduleSubject.Teacher> = coroutineScope {
    suspend fun <T> optional(fallback: T, load: suspend () -> T): T = runCatching {
        if (forShareLink) withTimeoutOrNull(5.seconds) { load() } ?: fallback else load()
    }.getOrDefault(fallback)
    // Параллельно: по очереди сроки складывались бы. Заочный индекс ссылке по хешу не
    // вспомогательный, а единственный нужный – ему общий срок ссылки, а не 5 с.
    val extramural = async {
        if (fullTimeOptional) runCatching { zaoch.getTeacherKeys() }.getOrDefault(emptyList())
        else optional(emptyList()) { zaoch.getTeacherKeys() }
    }
    val fullNames = async { optional(emptyMap()) { zaoch.getTeacherFullNames() } }
    val fullTime = if (fullTimeOptional) optional(emptyList()) { teachers.getTeachers() } else teachers.getTeachers()
    mergeTeachers(fullTime, extramural.await(), fullNames.await())
}
