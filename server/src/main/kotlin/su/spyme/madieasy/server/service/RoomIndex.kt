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
import org.slf4j.LoggerFactory
import su.spyme.madieasy.data.model.Group
import su.spyme.madieasy.data.model.RoomOccupancy
import su.spyme.madieasy.data.model.WeekSchedule
import su.spyme.madieasy.data.model.buildRoomOccupancy
import su.spyme.madieasy.data.model.searchRooms
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * Занятость всех кабинетов МАДИ. Своего задания «расписание аудитории» у
 * МАДИ нет, поэтому собираем его сами из расписаний всех очных групп: через
 * минуту после старта и дальше каждую ночь. Индекс живёт в памяти — после
 * перезапуска поиск минут десять отвечает «ещё собираем», и клиенты
 * показывают кабинеты своей группы.
 *
 * Сами расписания тоже остаются в памяти — из них строятся публичные
 * страницы групп и преподавателей, не обращаясь к МАДИ на каждый заход.
 */
class RoomIndex(private val service: MadiService) {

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
        delay(1.minutes)
        while (isActive) {
            runCatching { crawl() }.onFailure { log.warn("Не собрал занятость аудиторий: ${it.message}") }
            delay(untilNight(Clock.System.now()))
        }
    }

    internal suspend fun crawl() {
        val groups = service.getGroups()
        val schedules = LinkedHashMap<Group, WeekSchedule>()
        for (group in groups) {
            runCatching { service.getSchedule(group.id) }.onSuccess { schedules[group] = it }
            // МАДИ один на всех: идём по группам по одной и с паузой.
            delay(PAUSE)
        }
        // Если МАДИ лежал половину обхода, лучше оставить вчерашний индекс.
        if (schedules.size < groups.size / 2 && rooms != null) {
            log.warn("Занятость аудиторий: ответили ${schedules.size} из ${groups.size} групп, оставляю прежнюю")
            return
        }
        rooms = buildRoomOccupancy(schedules.mapKeys { it.key.name })
        snapshot = ScheduleSnapshot(schedules, Clock.System.now())
        log.info("Занятость аудиторий: ${rooms?.size} кабинетов по ${schedules.size} из ${groups.size} групп")
    }

    companion object {
        private val PAUSE: Duration = 1.seconds
        private val MOSCOW = TimeZone.of("Europe/Moscow")
        private val NIGHT = LocalTime(3, 30)

        /** Сколько ждать до ближайших 03:30 по Москве — ночью МАДИ свободен. */
        internal fun untilNight(now: Instant): Duration {
            val today = now.toLocalDateTime(MOSCOW).date
            val tonight = LocalDateTime(today, NIGHT).toInstant(MOSCOW)
            val next = if (tonight > now) tonight else LocalDateTime(today.plus(1, DateTimeUnit.DAY), NIGHT).toInstant(MOSCOW)
            return next - now
        }
    }
}

class ScheduleSnapshot(val groups: Map<Group, WeekSchedule>, val builtAt: Instant)
