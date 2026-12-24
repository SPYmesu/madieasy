package su.spyme.madieasy.server.notifications

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import su.spyme.madieasy.data.model.DaySchedule
import su.spyme.madieasy.data.model.Frequency
import su.spyme.madieasy.data.model.Group
import su.spyme.madieasy.data.model.Lesson
import su.spyme.madieasy.data.model.LessonType
import su.spyme.madieasy.data.model.NotificationSettings
import su.spyme.madieasy.data.model.WeekSchedule
import su.spyme.madieasy.data.model.WeekType
import su.spyme.madieasy.server.service.weekTypeCacheKey
import su.spyme.madieasy.server.bot.TelegramBot
import su.spyme.madieasy.server.cache.CacheService
import su.spyme.madieasy.server.offlineMadi
import su.spyme.madieasy.server.seed
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals

class NotificationServiceTest {

    private val userId = 42L
    private val group = Group(1, "Z9_TEST_NONEXISTENT")

    // Понедельник 12 октября: первая пара в 09:55, уведомление за 30 минут — в 09:25.
    private val schedule = WeekSchedule(
        listOf(DaySchedule("Понедельник", listOf(Lesson("09:55 - 11:25", "Z9_TEST_NONEXISTENT", LessonType.LAB, Frequency.WEEKLY, "", "")))),
    )
    private fun moscow(h: Int, m: Int, s: Int = 0) =
        LocalDateTime(2026, 10, 12, h, m, s).toInstant(TimeZone.of("Europe/Moscow"))

    /** Хранилище в памяти: настоящий [NotificationStore] ходит в Postgres. */
    private class MemoryStore(var users: List<Pair<Long, NotificationState>>) : NotificationStore("", "", "") {
        val sent = mutableSetOf<Pair<Long, String>>()
        var deleted = mutableListOf<Long>()
        override fun all() = users
        /** Что пользователь сохранил уже после того, как тик прочитал [users]. */
        var changed: NotificationState? = null
        override fun get(userId: Long) = changed ?: users.firstOrNull { it.first == userId }?.second
        override fun markSent(userId: Long, occurrenceId: String) = sent.add(userId to occurrenceId)
        override fun unmarkSent(userId: Long, occurrenceId: String) { sent.remove(userId to occurrenceId) }
        val updatedAt = mutableMapOf<Long, kotlinx.datetime.Instant>()
        override fun deleteUnchanged(userId: Long, since: kotlinx.datetime.Instant): Int {
            if (updatedAt[userId]?.let { it >= since } == true) return 0
            deleted += userId
            return 1
        }
        override fun put(userId: Long, state: NotificationState) = 1
        override fun updateGroup(userId: Long, old: Group, group: Group): Int {
            val state = get(userId)?.takeIf { it.group == old } ?: return 0
            changed = state.copy(group = group)
            return 1
        }
        override fun cleanupSent() = 0
    }

    /** Telegram, который отвечает на очередные sendMessage заданными статусами; по умолчанию — 200. */
    private class FakeTelegram(vararg statuses: HttpStatusCode, lostAnswers: Boolean = false) {
        private val queue = statuses.toMutableList()
        val attempts = CopyOnWriteArrayList<String>()
        val client = HttpClient(MockEngine { request ->
            attempts += request.url.encodedPath
            if (lostAnswers) throw java.net.SocketTimeoutException("Read timed out")
            val status = synchronized(queue) { queue.removeFirstOrNull() } ?: HttpStatusCode.OK
            val body = if (status == HttpStatusCode.OK) """{"ok":true,"result":{}}"""
            else """{"ok":false,"error_code":${status.value},"description":"x"}"""
            respond(body, status, headersOf(HttpHeaders.ContentType, "application/json"))
        })
    }

    private fun service(
        store: MemoryStore,
        telegram: FakeTelegram,
        cache: CacheService = CacheService(SimpleMeterRegistry()),
        scheduleKnown: Boolean = true,
    ): NotificationService {
        cache.seed(weekTypeCacheKey(), WeekType.UNKNOWN)
        cache.seed("weekCalendar", emptyList<su.spyme.madieasy.data.model.WeekCalendarEntry>())
        cache.seed("groups", listOf(group))
        if (scheduleKnown) cache.seed("schedule:${group.id}:${group.name}", schedule)
        val bot = TelegramBot(telegram.client, "123456:Z9_TEST_NONEXISTENT", "https://example.invalid", SimpleMeterRegistry())
        return NotificationService(store, offlineMadi(cache), bot, SimpleMeterRegistry())
    }

    private val state = NotificationState(NotificationSettings(firstLessonEnabled = true, firstLessonMinutes = 30), group)

    private fun sendCalls(telegram: FakeTelegram) = telegram.attempts.count { it.endsWith("/sendMessage") }

    @Test
    fun `уведомление, которое Telegram не принял, уходит повторно в пределах окна`() = runBlocking {
        val store = MemoryStore(listOf(userId to state))
        val telegram = FakeTelegram(HttpStatusCode.TooManyRequests)
        val service = service(store, telegram)

        service.tick(moscow(9, 25))
        assertEquals(1, sendCalls(telegram))

        // Прод-цикл тикает раз в минуту: срабатывание 09:25 к этому моменту уже в прошлом.
        service.tick(moscow(9, 26))
        assertEquals(2, sendCalls(telegram))
    }

    @Test
    fun `отказ навсегда не повторяется`() = runBlocking {
        val store = MemoryStore(listOf(userId to state))
        val telegram = FakeTelegram(HttpStatusCode.BadRequest)
        val service = service(store, telegram)

        for (m in 25..28) service.tick(moscow(9, m))

        assertEquals(1, sendCalls(telegram))
    }

    @Test
    fun `потерянный ответ Telegram даёт один повтор, а не копию каждую минуту`() = runBlocking {
        val store = MemoryStore(listOf(userId to state))
        val telegram = FakeTelegram(lostAnswers = true)
        val service = service(store, telegram)

        for (m in 25..31) service.tick(moscow(9, m))

        assertEquals(2, sendCalls(telegram))
    }

    @Test
    fun `расписание, которое не загрузилось вовремя, не теряет напоминание`() = runBlocking {
        val telegram = FakeTelegram()
        val cache = CacheService(SimpleMeterRegistry())
        val service = service(MemoryStore(listOf(userId to state)), telegram, cache, scheduleKnown = false)

        service.tick(moscow(9, 25))
        assertEquals(0, sendCalls(telegram))

        cache.seed("schedule:${group.id}:${group.name}", schedule)
        service.tick(moscow(9, 27))
        assertEquals(1, sendCalls(telegram))
    }

    @Test
    fun `id группы отдали другой – её расписание прежнему подписчику не уходит`() = runBlocking {
        // Имя `#<id>` ещё не узнали: такая подписка живёт по id.
        for ((name, expected) in listOf(group.name to 0, "#${group.id}" to 1)) {
            val telegram = FakeTelegram()
            val cache = CacheService(SimpleMeterRegistry())
            cache.seed("groups", listOf(Group(group.id, "Z9_NEW")))
            cache.seed("schedule:${group.id}:Z9_NEW", schedule)
            val store = MemoryStore(listOf(userId to state.copy(group = Group(group.id, name))))
            service(store, telegram, cache, scheduleKnown = false).tick(moscow(9, 25))
            assertEquals(expected, sendCalls(telegram), name)
        }
    }

    @Test
    fun `группу под новым id находим по имени, но выбранную во время тика не затираем`() = runBlocking {
        val moved = Group(group.id + 1, group.name)
        val taken = Group(group.id, "Z9_NEW")
        for ((chosen, expected) in listOf(null to moved, taken to taken)) {
            val telegram = FakeTelegram()
            val cache = CacheService(SimpleMeterRegistry())
            cache.seed("groups", listOf(taken, moved))
            cache.seed("schedule:${moved.id}:${moved.name}", schedule)
            val store = MemoryStore(listOf(userId to state))
            store.changed = chosen?.let { state.copy(group = it) }
            service(store, telegram, cache, scheduleKnown = false).tick(moscow(9, 25))
            assertEquals(expected, store.get(userId)?.group)
            assertEquals(if (chosen == null) 1 else 0, sendCalls(telegram))
        }
    }

    @Test
    fun `после смены настроек прежнее недоставленное не догоняется`() = runBlocking {
        val store = MemoryStore(listOf(userId to state))
        val telegram = FakeTelegram(HttpStatusCode.TooManyRequests)
        val service = service(store, telegram)

        service.tick(moscow(9, 25))
        assertEquals(1, sendCalls(telegram))

        // Выключил и включил с другими настройками. Срабатывание прежнее, 09:25: в обычное окно
        // этого тика оно не входит, только в окно долга.
        store.users = listOf(userId to state.copy(settings = state.settings.copy(afterGapMinutes = 11)))
        service.tick(moscow(9, 27))
        assertEquals(1, sendCalls(telegram))
    }

    @Test
    fun `настройки сменили, пока шёл тик – прежний план не уходит, новый догоняет следующий`() = runBlocking {
        val store = MemoryStore(listOf(userId to state))
        val telegram = FakeTelegram()
        val service = service(store, telegram)

        val fresh = state.copy(settings = state.settings.copy(afterGapMinutes = 11))
        store.changed = fresh
        service.tick(moscow(9, 25))
        assertEquals(0, sendCalls(telegram))

        store.users = listOf(userId to fresh)
        // Срабатывание 09:25 ровно на границе: обычное окно 09:26:01 его уже не захватит.
        service.tick(moscow(9, 26, 1))
        assertEquals(1, sendCalls(telegram))
    }

    @Test
    fun `принятое уведомление не дублируется на следующих тиках`() = runBlocking {
        val store = MemoryStore(listOf(userId to state))
        val telegram = FakeTelegram()
        val service = service(store, telegram)

        service.tick(moscow(9, 25))
        service.tick(moscow(9, 25, 20))
        service.tick(moscow(9, 25, 40))

        assertEquals(1, sendCalls(telegram))
    }

    @Test
    fun `минуты, пока шёл долгий тик, догоняются следующим`() = runBlocking {
        val store = MemoryStore(listOf(userId to state))
        val telegram = FakeTelegram()
        val service = service(store, telegram)

        // Прошлый тик начался в 09:20 и шёл семь минут — срабатывание в 09:25 он не застал.
        service.tick(moscow(9, 20))
        service.tick(moscow(9, 27))

        assertEquals(1, sendCalls(telegram))
    }

    @Test
    fun `заблокировавшему бота не пишем повторно и забываем его`() = runBlocking {
        val store = MemoryStore(listOf(userId to state))
        val telegram = FakeTelegram(HttpStatusCode.Forbidden)
        val service = service(store, telegram)

        service.tick(moscow(9, 25))
        service.tick(moscow(9, 25, 30))

        assertEquals(1, sendCalls(telegram))
        assertEquals(listOf(userId), store.deleted)
    }

    @Test
    fun `подписку, включённую заново во время тика, 403 не удаляет`() = runBlocking {
        val store = MemoryStore(listOf(userId to state))
        store.updatedAt[userId] = moscow(9, 25, 30)
        val service = service(store, FakeTelegram(HttpStatusCode.Forbidden))

        service.tick(moscow(9, 25))

        assertEquals(emptyList<Long>(), store.deleted)
    }
}
