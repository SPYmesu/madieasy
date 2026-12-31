package su.spyme.madieasy.server.service

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.datetime.Clock
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.Instant
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.plus
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.slf4j.LoggerFactory
import su.spyme.madieasy.data.model.Group
import su.spyme.madieasy.data.model.RoomOccupancy
import su.spyme.madieasy.data.model.WeekSchedule
import su.spyme.madieasy.data.model.buildRoomOccupancy
import su.spyme.madieasy.data.model.searchRooms
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * Занятость всех кабинетов МАДИ. Своего задания «расписание аудитории» у
 * МАДИ нет, поэтому собираем его сами из расписаний всех очных групп: через
 * минуту после старта и дальше каждую ночь. Обход идёт минут десять, и
 * прежний индекс отвечает, пока новый не собран целиком. Следом так же
 * обходятся экзамены – чтобы они были в кэше, когда МАДИ ляжет.
 *
 * Сами расписания тоже остаются в памяти — из них строятся публичные
 * страницы групп и преподавателей, не обращаясь к МАДИ на каждый заход.
 *
 * Последний снимок лежит в [stateFile]: после перезапуска сервер отвечает
 * по нему сразу, а не «ещё собираем». Без файла — только память.
 */
class RoomIndex(
    private val service: MadiService,
    private val stateFile: File? = null,
    /** Пауза между группами при обходе. */
    private val pause: Duration = 1.seconds,
) {

    private val log = LoggerFactory.getLogger(RoomIndex::class.java)

    @Volatile
    private var rooms: List<RoomOccupancy>? = null

    /** Расписания очных групп с последнего обхода; null — обхода ещё не было. */
    @Volatile
    var snapshot: ScheduleSnapshot? = null
        private set

    /** null — индекс ещё не собран. */
    fun search(query: String, limit: Int): List<RoomOccupancy>? = rooms?.searchRooms(query, limit)

    fun start(scope: CoroutineScope): Job = scope.launch {
        load()
        delay(1.minutes)
        var examsFrom = Instant.DISTANT_PAST
        while (isActive) {
            runCatching { crawl() }.onFailure { log.warn("Не собрал занятость аудиторий: ${it.message}") }
            // Отдельно от расписаний: те МАДИ мог снять на сессию, и их обход ничего не опубликует.
            if (Clock.System.now() >= examsFrom) {
                val done = runCatching { crawlExams() }.onFailure { log.warn("Не обошёл экзамены: ${it.message}") }.getOrDefault(false)
                if (done) examsFrom = Clock.System.now().let { it + untilNight(it) }
            }
            // Индекса нет вовсе (пустой том, МАДИ лежал при старте) — не ждём до ночи:
            // до неё поиск аудиторий отвечал бы 503, а страницы групп были бы пусты.
            delay(if (rooms == null) RETRY_EMPTY else untilNight(Clock.System.now()))
        }
    }

    internal suspend fun crawl() {
        val groups = service.getGroups()
        val schedules = LinkedHashMap<Group, WeekSchedule>()
        // По id вместе с именем: прежний id МАДИ мог выдать другой группе.
        val previous = snapshot?.groups.orEmpty()
        // Запоминаем сразу: к концу обхода запись могла вытесниться из кэша вместе с подтверждением.
        val removed = mutableSetOf<Group>()
        var answered = 0
        for (group in groups) {
            // Ждём сам ответ: иначе медленному МАДИ уходило бы по нескольку запросов сразу, а в индекс – вчерашнее.
            runCatching { service.getCachedSchedule(group, awaitFresh = true) }
                .onSuccess { cached ->
                    val week = cached.value
                    if (service.isScheduleRemoved(group)) removed += group
                    // Пустое – возможно, техработы, а в кэше группы нет: прежнее держим, пока пустота не подтвердится.
                    val known = previous[group]?.takeIf { it.days.isNotEmpty() && week.days.isEmpty() && group !in removed }
                    schedules[group] = known ?: week
                    // Прежнее вместо ответа (сбой или техработы) – не ответ: иначе старое вышло бы под сегодняшней датой.
                    if (!cached.failed && known == null) answered++
                }
                // Не ответившая группа остаётся с прежним расписанием, а не пропадает из индекса.
                .onFailure { previous[group]?.let { old -> schedules[group] = old } }
            // МАДИ один на всех: идём по группам по одной и с паузой.
            delay(pause)
        }
        // Если МАДИ лежал половину обхода, лучше оставить вчерашний индекс. Обход без единого
        // расписания (пустой список групп, МАДИ не отвечал) не публикуется: он стёр бы и снимок
        // в памяти, и файл на диске. Другое дело, если МАДИ расписания и правда снял.
        if (schedules.none { (group, week) -> week.days.isNotEmpty() || group in removed } || (answered * 2 < groups.size && rooms != null)) {
            log.warn("Занятость аудиторий: ответили $answered из ${groups.size} групп, оставляю прежнюю")
            return
        }
        val s = ScheduleSnapshot(schedules, Clock.System.now())
        publish(s)
        log.info("Занятость аудиторий: ${rooms?.size} кабинетов по ${schedules.size} из ${groups.size} групп")
        save(s)
    }

    /**
     * Экзамены в снимок не входят: обход кладёт их в кэш, а тот переживает и сбой МАДИ, и
     * перезапуск. Иначе группа, которую на этом экземпляре не открывали, при сбое получала 502.
     * true – обновлены по всем группам.
     */
    internal suspend fun crawlExams(): Boolean {
        val groups = service.getGroups()
        var left = groups
        for (attempt in 1..EXAM_ATTEMPTS) {
            left = left.filter { group ->
                val failed = runCatching { service.getCachedExams(group, awaitFresh = true).failed }.getOrDefault(true)
                delay(pause)
                failed
            }
            if (left.isEmpty() || attempt == EXAM_ATTEMPTS) break
            // После одного таймаута кэш минуту отказывает всем ключам без записи (STALE_RETRY).
            delay(pause * 60)
        }
        log.info("Экзамены: обновил ${groups.size - left.size} из ${groups.size} групп")
        return left.isEmpty()
    }

    private fun publish(s: ScheduleSnapshot) {
        rooms = buildRoomOccupancy(s.groups.mapKeys { it.key.name })
        snapshot = s
    }

    /** Через временный файл: при падении посреди записи остаётся прежний снимок. */
    internal fun save(s: ScheduleSnapshot) {
        val file = stateFile ?: return
        runCatching {
            val tmp = File(file.path + ".tmp")
            GZIPOutputStream(tmp.outputStream()).bufferedWriter().use { it.write(json.encodeToString(s)) }
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        }.onFailure { log.warn("Не сохранил снимок занятости в $file: ${it.message}") }
    }

    internal fun load() {
        val file = stateFile?.takeIf { it.isFile } ?: return
        // Не прочитался (например, сменились модели) — просто ждём обхода.
        runCatching { json.decodeFromString<ScheduleSnapshot>(GZIPInputStream(file.inputStream()).bufferedReader().use { it.readText() }) }
            .onSuccess {
                publish(it)
                log.info("Занятость аудиторий: снимок от ${it.builtAt}, ${rooms?.size} кабинетов по ${it.groups.size} групп")
            }
            .onFailure { log.warn("Не прочитал снимок занятости $file: ${it.message}") }
    }

    companion object {
        private val json = Json { allowStructuredMapKeys = true; ignoreUnknownKeys = true }
        private val MOSCOW = TimeZone.of("Europe/Moscow")
        private val NIGHT = LocalTime(3, 30)
        private val RETRY_EMPTY = 15.minutes
        private const val EXAM_ATTEMPTS = 3

        /** Сколько ждать до ближайших 03:30 по Москве — ночью МАДИ свободен. */
        internal fun untilNight(now: Instant): Duration {
            val today = now.toLocalDateTime(MOSCOW).date
            val tonight = LocalDateTime(today, NIGHT).toInstant(MOSCOW)
            val next = if (tonight > now) tonight else LocalDateTime(today.plus(1, DateTimeUnit.DAY), NIGHT).toInstant(MOSCOW)
            return next - now
        }
    }
}

@Serializable
class ScheduleSnapshot(val groups: Map<Group, WeekSchedule>, val builtAt: Instant)
