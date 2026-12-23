package su.spyme.madieasy.server.notifications

import io.micrometer.core.instrument.MeterRegistry

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.datetime.Clock
import kotlinx.datetime.Instant
import kotlinx.datetime.TimeZone
import org.slf4j.LoggerFactory
import su.spyme.madieasy.data.model.AcademicCalendar
import su.spyme.madieasy.data.model.NotificationSettings
import su.spyme.madieasy.data.model.WeekCalendarEntry
import su.spyme.madieasy.data.model.WeekSchedule
import su.spyme.madieasy.data.model.WeekType
import su.spyme.madieasy.data.notification.PlannedNotification
import su.spyme.madieasy.data.notification.planNotifications
import su.spyme.madieasy.server.bot.TelegramBot
import su.spyme.madieasy.server.service.MadiService
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

private val MOSCOW = TimeZone.of("Europe/Moscow")

/**
 * Уведомления, которые пора слать в минуту [now]: срабатывание в окне
 * `(from, now + 5 с]`. По умолчанию окно начинается минутой раньше — запас на
 * пропущенный тик (рестарт, пауза GC), пять секунд вперёд — на дрейф часов.
 * План тот же, что у мобилки: первая пара дня и пара после окна, праздники и
 * каникулы по учебному графику пропускаются.
 */
internal fun dueNotifications(
    schedule: WeekSchedule,
    weekType: WeekType,
    weekCalendar: List<WeekCalendarEntry>,
    calendar: AcademicCalendar?,
    settings: NotificationSettings,
    now: Instant,
    from: Instant = now - 60.seconds,
): List<PlannedNotification> {
    val until = (now + 5.seconds).toEpochMilliseconds()
    return planNotifications(schedule, weekType, weekCalendar, calendar, settings, from, MOSCOW)
        .filter { it.triggerAtMillis <= until }
}

/** Текст сообщения: «🔔 <b>Предмет</b>» и строкой ниже время и аудитория. */
internal fun notificationText(n: PlannedNotification): String {
    fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
    return "🔔 <b>${esc(n.title)}</b>\n${esc(n.body.removeSuffix(" · "))}"
}

/**
 * Рассылка уведомлений от бота: раз в минуту, на границе минуты — времена
 * срабатывания кратны минуте. Работает только на экземпляре с ботом.
 */
class NotificationService(
    private val store: NotificationStore,
    private val madi: MadiService,
    private val bot: TelegramBot,
    private val registry: MeterRegistry,
) {
    private val log = LoggerFactory.getLogger(NotificationService::class.java)

    // Конец окна прошлого удачного тика. Тик обходит всех по очереди, и после
    // истечения кэша расписаний может идти дольше минуты: без этой границы
    // минуты, пока он шёл, не попадали ни в одно окно. Дубли отсекает markSent.
    private var lastWindowEnd: Instant? = null

    // С какого момента окно надо пройти заново: сообщение не ушло или план не посчитался.
    // Настройки – те, при которых это случилось: сменил их пользователь – долг не его.
    private class Owed(val from: Instant, val state: NotificationState)
    private var owed = emptyMap<Long, Owed>()

    // Уведомления с потерянным ответом Telegram: повторяем один раз. Пропуск хуже дубля,
    // но без предела при долгих таймаутах копия уходила бы каждую минуту.
    private val unclearOnce = mutableSetOf<String>()

    fun start(scope: CoroutineScope) = scope.launch {
        while (isActive) {
            val now = Clock.System.now()
            runCatching { tick(now) }.onFailure { log.warn("Рассылка уведомлений упала: ${it.message}") }
            delay(60_000 - Clock.System.now().toEpochMilliseconds() % 60_000)
        }
    }

    internal suspend fun tick(now: Instant) {
        val users = io { store.all() }
        val from = lastWindowEnd?.let { minOf(it, now - 60.seconds) }?.coerceAtLeast(now - MAX_CATCH_UP)
            ?: (now - 60.seconds)
        lastWindowEnd = now + 5.seconds
        if (users.isEmpty()) return
        val failed = mutableMapOf<Long, Owed>()
        val weekType = runCatching { madi.getWeekType() }.getOrDefault(WeekType.UNKNOWN)
        val weekCalendar = runCatching { madi.getWeekCalendar() }.getOrDefault(emptyList())
        for ((userId, saved) in users) {
            var state = saved
            val userFrom = owed[userId]?.takeIf { it.state == saved }?.let { minOf(it.from, from) }?.coerceAtLeast(now - MAX_CATCH_UP) ?: from
            runCatching {
                // МАДИ к новому учебному году переназначает id групп: старый отдаёт пустое
                // расписание или уже чужое, а группа с тем же именем — под новым.
                // `#<id>` – имя, которого webapp ещё не узнал.
                val current = runCatching { madi.getGroups() }.getOrNull()?.firstOrNull { it.id == state.group.id }
                val reassigned = current != null && current.name != state.group.name && !state.group.name.startsWith("#")
                var schedule = if (reassigned) WeekSchedule(days = emptyList()) else madi.getSchedule(state.group.id)
                if (schedule.days.isEmpty()) {
                    madi.getGroups().firstOrNull { it.name == state.group.name && it.id != state.group.id }?.let { fresh ->
                        io { store.updateGroup(userId, state.group.id, fresh) }
                        state = state.copy(group = fresh)
                        schedule = madi.getSchedule(fresh.id)
                    }
                }
                val calendar = state.calendar?.let { runCatching { madi.getCalendar(it) }.getOrNull() }
                for (n in dueNotifications(schedule, weekType, weekCalendar, calendar, state.settings, now, userFrom)) {
                    // Настройки могли сменить, пока шёл тик: план по прежним уже не нужен,
                    // а обычное окно по новым пройдёт следующий тик.
                    val current = io { store.get(userId) }
                    if (current != state) {
                        current?.let { failed[userId] = Owed(from, it) }
                        break
                    }
                    val occurrenceId = "${n.triggerAtMillis}:${n.title}"
                    if (!io { store.markSent(userId, occurrenceId) }) continue
                    val result = bot.send(userId, notificationText(n))
                    registry.counter("notifications_sent_total", "outcome", result.name.lowercase()).increment()
                    when (result) {
                        // Заблокировал бота — слать больше некому.
                        TelegramBot.SendResult.FORBIDDEN -> io { store.deleteUnchanged(userId, since = now) }
                        // Не дошло (лимит, сеть, 5xx): отметку снимаем, и следующий тик
                        // в пределах окна отправит уведомление снова.
                        TelegramBot.SendResult.FAILED, TelegramBot.SendResult.UNCLEAR -> {
                            if (result == TelegramBot.SendResult.UNCLEAR && !unclearOnce.add("$userId:$occurrenceId")) continue
                            io { store.unmarkSent(userId, occurrenceId) }
                            // На миллисекунду раньше: иначе строгое «срабатывание > from» отбросит его.
                            val before = Instant.fromEpochMilliseconds(n.triggerAtMillis - 1)
                            failed[userId] = Owed(minOf(failed[userId]?.from ?: before, before), state)
                        }
                        // Отказ навсегда не повторяем: отметка остаётся.
                        TelegramBot.SendResult.OK, TelegramBot.SendResult.REJECTED -> Unit
                    }
                }
            }.onFailure {
                currentCoroutineContext().ensureActive()
                log.warn("Уведомления для ${state.group.name} не посчитаны: ${it.message}")
                // Следующий тик пройдёт это окно заново; отправленное отсечёт markSent.
                failed[userId] = Owed(userFrom, state)
            }
        }
        owed = failed
        if (now.epochSeconds / 60 % 60 == 0L) io { store.cleanupSent() }
        unclearOnce.removeAll { it.substringBefore(':').toLong() !in failed }
    }

    private suspend fun <T> io(block: () -> T): T = withContext(Dispatchers.IO) { block() }

    private companion object {
        // Дальше не догоняем: после долгого простоя напоминание о давно начавшейся паре бесполезно.
        val MAX_CATCH_UP = 10.minutes
    }
}
