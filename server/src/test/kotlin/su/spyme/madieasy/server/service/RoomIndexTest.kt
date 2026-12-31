package su.spyme.madieasy.server.service

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respondError
import io.ktor.client.engine.mock.respondOk
import io.ktor.http.HttpStatusCode
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.Instant
import kotlinx.datetime.LocalDate
import su.spyme.madieasy.data.model.DaySchedule
import su.spyme.madieasy.data.model.ExamScheduleState
import su.spyme.madieasy.data.model.Frequency
import su.spyme.madieasy.data.model.Group
import su.spyme.madieasy.data.model.Lesson
import su.spyme.madieasy.data.model.LessonType
import su.spyme.madieasy.data.model.WeekSchedule
import su.spyme.madieasy.data.network.MadiApi
import su.spyme.madieasy.server.cache.CacheService
import su.spyme.madieasy.server.offlineMadi
import su.spyme.madieasy.server.seed
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class RoomIndexTest {

    private val dir = Files.createTempDirectory("state").toFile()
    private val file = dir.resolve("rooms.json.gz")

    @AfterTest
    fun cleanUp() {
        dir.deleteRecursively()
    }

    private fun week(room: String) = WeekSchedule(
        listOf(
            DaySchedule(
                "Понедельник",
                listOf(Lesson("09:00-10:30", "Z9_TEST_NONEXISTENT", LessonType.LECTURE, Frequency.WEEKLY, room, "Z9_TEST_NONEXISTENT")),
            ),
        ),
    )

    private val good = ScheduleSnapshot(
        mapOf(Group(1, "Z9_TEST_NONEXISTENT") to week("999z")),
        Instant.parse("2026-10-12T00:30:00Z"),
    )

    /** Индекс, которому МАДИ отдаёт [groups], расписания — только из [schedules], а на остальное отвечает ошибкой. */
    private fun index(groups: List<Group>, schedules: Map<Group, WeekSchedule> = emptyMap()): RoomIndex {
        val cache = CacheService(SimpleMeterRegistry())
        cache.seed("groups", groups)
        schedules.forEach { (g, w) -> cache.seed("schedule:${g.id}:${g.name}", w) }
        return RoomIndex(offlineMadi(cache), file, pause = 0.seconds)
    }

    @Test
    fun nextCrawlIsAtHalfPastThreeMoscowTime() {
        // 03:00 по Москве — до обхода полчаса.
        assertEquals(30.minutes, RoomIndex.untilNight(Instant.parse("2026-10-07T00:00:00Z")))
        // 04:00 по Москве — обход уже был, следующий завтра.
        assertEquals(23.hours + 30.minutes, RoomIndex.untilNight(Instant.parse("2026-10-07T01:00:00Z")))
    }

    @Test
    fun afterRestartAnswersFromSavedSnapshot() {
        index(emptyList()).save(good)

        val restarted = index(emptyList())
        assertNull(restarted.search("999z", 5))
        restarted.load()
        assertEquals(listOf("999z"), restarted.search("999z", 5)?.map { it.room })
        assertEquals(good.groups.values.single(), restarted.snapshot?.groups?.get(Group(1, "Z9_TEST_NONEXISTENT")))
    }

    @Test
    fun `пустой список групп не затирает снимок в памяти и на диске`() = runBlocking {
        val first = index(emptyList())
        first.save(good)
        first.load()

        first.crawl()

        assertEquals(listOf("999z"), first.search("999z", 5)?.map { it.room })
        assertEquals(good.builtAt, first.snapshot?.builtAt)
        val restarted = index(emptyList())
        restarted.load()
        assertEquals(listOf("999z"), restarted.search("999z", 5)?.map { it.room })
    }

    @Test
    fun `обход, где МАДИ не ответил ни по одной группе, не публикует пустой индекс`() = runBlocking {
        val groups = listOf(Group(1, "Z9_A"), Group(2, "Z9_B"))
        val fresh = index(groups)

        fresh.crawl()

        assertNull(fresh.snapshot)
        assertNull(fresh.search("999z", 5))
        assertEquals(false, file.exists())
    }

    @Test
    fun `обход, где ответила меньше половины групп, не заменяет прежний снимок`() = runBlocking {
        val groups = (1..4).map { Group(it, "Z9_$it") }
        val index = index(groups, mapOf(groups[0] to week("111z")))
        index.save(good)
        index.load()

        index.crawl()

        assertEquals(listOf("999z"), index.search("999z", 5)?.map { it.room })
        assertEquals(emptyList(), index.search("111z", 5))
        assertEquals(good.builtAt, index.snapshot?.builtAt)
    }

    @Test
    fun `обход, где ответили все группы, заменяет снимок`() = runBlocking {
        val groups = listOf(Group(1, "Z9_A"), Group(2, "Z9_B"))
        val index = index(groups, groups.associateWith { week("111z") })
        index.save(good)
        index.load()

        index.crawl()

        assertEquals(listOf("111z"), index.search("111z", 5)?.map { it.room })
        assertEquals(emptyList(), index.search("999z", 5))
    }

    @Test
    fun `расписание прежней группы из кэша не публикуется под группой, получившей её id`() = runBlocking {
        val groups = listOf(Group(1, "Z9_A"), Group(2, "Z9_NEW"))
        val index = index(groups, mapOf(groups[0] to week("111z"), Group(2, "Z9_OLD") to week("888z")))

        index.crawl()

        assertEquals(listOf("111z"), index.search("111z", 5)?.map { it.room })
        assertEquals(emptyList(), index.search("888z", 5))
    }

    @Test
    fun `не ответившая группа остаётся в индексе с прежним расписанием`() = runBlocking {
        val groups = listOf(Group(1, "Z9_A"), Group(2, "Z9_B"))
        val index = index(groups, mapOf(groups[0] to week("111z")))
        index.save(ScheduleSnapshot(mapOf(groups[0] to week("999z"), groups[1] to week("888z")), good.builtAt))
        index.load()

        index.crawl()

        assertEquals(listOf("111z"), index.search("111z", 5)?.map { it.room })
        assertEquals(listOf("888z"), index.search("888z", 5)?.map { it.room })
    }

    @Test
    fun `пустые расписания не затирают прежних`() = runBlocking {
        val group = Group(1, "Z9_TEST_NONEXISTENT")
        index(emptyList()).save(good)
        val empty = WeekSchedule(emptyList())
        val rooms = index(listOf(group), mapOf(group to empty))
        rooms.load()
        rooms.crawl()
        assertEquals(good.groups[group], rooms.snapshot?.groups?.get(group))
        assertEquals(good.builtAt, rooms.snapshot?.builtAt)

        // Остальные ответили – группа без записи в кэше всё равно не пропадает.
        val other = Group(2, "Z9_OTHER")
        val partly = index(listOf(group, other), mapOf(group to empty, other to week("998z")))
        partly.load()
        partly.crawl()
        assertEquals<List<WeekSchedule?>?>(listOf(good.groups[group], week("998z")), partly.snapshot?.groups?.values?.toList())

        // Прежнего нет – пустота не публикуется: через пару минут обход повторится.
        file.delete()
        val fresh = index(listOf(group), mapOf(group to empty))
        fresh.crawl()
        assertNull(fresh.snapshot)
    }

    @Test
    fun `расписание, которое МАДИ снял, уходит из индекса через три дня`() = runBlocking {
        index(emptyList()).save(good)
        val group = Group(1, "Z9_TEST_NONEXISTENT")
        val other = Group(2, "Z9_OTHER")
        var time = 0L
        val cache = CacheService(SimpleMeterRegistry()) { time }
        cache.getOrLoad("groups", 1000.hours) { listOf(group, other) }
        cache.getOrLoad("schedule:2:Z9_OTHER", 1000.hours) { week("998z") }
        var up = true
        val api = MadiApi(HttpClient(MockEngine { if (up) respondOk("<html>Пусто</html>") else respondError(HttpStatusCode.BadGateway) }))
        val rooms = RoomIndex(MadiService(api, cache, SimpleMeterRegistry()), file, pause = 0.seconds)
        rooms.load()

        rooms.crawl()
        assertEquals(good.groups[group], rooms.snapshot?.groups?.get(group))
        time += CacheService.EMPTY_GRACE.inWholeMilliseconds
        // Срок вышел, но МАДИ лежит: сбой пустоту не подтверждает.
        up = false
        rooms.crawl()
        assertEquals(good.groups[group], rooms.snapshot?.groups?.get(group))
        up = true
        time += CacheService.EMPTY_TTL.inWholeMilliseconds
        rooms.crawl()
        assertEquals(WeekSchedule(emptyList()), rooms.snapshot?.groups?.get(group))
    }

    @Test
    fun `сняты расписания всех групп – индекс пустеет`() = runBlocking {
        index(emptyList()).save(good)
        val group = Group(1, "Z9_TEST_NONEXISTENT")
        var time = 0L
        val cache = CacheService(SimpleMeterRegistry()) { time }
        cache.getOrLoad("groups", 1000.hours) { listOf(group) }
        val api = MadiApi(HttpClient(MockEngine { respondOk("<html>Пусто</html>") }))
        val rooms = RoomIndex(MadiService(api, cache, SimpleMeterRegistry()), file, pause = 0.seconds)
        rooms.load()
        rooms.crawl()
        assertEquals(good.groups, rooms.snapshot?.groups)
        time += CacheService.EMPTY_GRACE.inWholeMilliseconds
        rooms.crawl()
        assertEquals(mapOf(group to WeekSchedule(emptyList())), rooms.snapshot?.groups)
    }

    @Test
    fun `экзамены из обхода переживают техработы и сбой МАДИ, но не прямой ответ об их отсутствии`() = runBlocking {
        val group = Group(1, "Z9_TEST_NONEXISTENT")
        var time = 0L
        val cache = CacheService(SimpleMeterRegistry()) { time }
        cache.getOrLoad("groups", 1000.hours) { listOf(group) }
        var page: String? = "Информация будет доступна с 15-12-2026"
        val api = MadiApi(HttpClient(MockEngine { page?.let { respondOk(it) } ?: respondError(HttpStatusCode.BadGateway) }))
        val madi = MadiService(api, cache, SimpleMeterRegistry())
        val rooms = RoomIndex(madi, file, pause = 0.seconds)
        assertEquals(true, rooms.crawlExams())

        val known = ExamScheduleState.NotYet(LocalDate(2026, 12, 15))
        for ((next, expected) in listOf("<html>Техработы</html>" to known, null to known, "Информация не найдена" to ExamScheduleState.NoData)) {
            page = next
            time += 24.hours.inWholeMilliseconds
            rooms.crawlExams()
            assertEquals(expected, madi.getExamSchedule(group), next)
        }
    }

    @Test
    fun `группу, на которой МАДИ сорвался, обход экзаменов спрашивает ещё раз`() = runBlocking {
        val groups = (1..3).map { Group(it, "Z9_$it") }
        val cache = CacheService(SimpleMeterRegistry())
        cache.seed("groups", groups)
        var calls = 0
        val api = MadiApi(HttpClient(MockEngine {
            if (++calls == 1) respondError(HttpStatusCode.BadGateway) else respondOk("Информация будет доступна с 15-12-2026")
        }))
        val rooms = RoomIndex(MadiService(api, cache, SimpleMeterRegistry()), file, pause = 0.seconds)

        assertEquals(true, rooms.crawlExams())
        assertEquals(4, calls)
        // МАДИ лежит, записей нет: попытки кончаются, а не идут до утра.
        assertEquals(false, index(groups).crawlExams())
    }

    @Test
    fun `обход экзаменов повторяет неудачное обновление, даже если прежние экзамены в кэше есть`() = runBlocking {
        val group = Group(1, "Z9_TEST_NONEXISTENT")
        var time = 0L
        // Каждое чтение часов – минута: к повторному проходу STALE_RETRY уже истёк.
        val cache = CacheService(SimpleMeterRegistry()) { time += 60_000; time }
        cache.getOrLoad("groups", 1000.hours) { listOf(group) }
        var date = "15-12-2026"
        var fail = false
        var calls = 0
        val api = MadiApi(HttpClient(MockEngine {
            calls++
            if (fail) {
                fail = false
                // Дольше STALE_WAIT: пользователю уже отдали бы прежнее, а обход должен дождаться сбоя.
                delay(CacheService.STALE_WAIT + 500.milliseconds)
                respondError(HttpStatusCode.BadGateway)
            } else respondOk("Информация будет доступна с $date")
        }))
        val rooms = RoomIndex(MadiService(api, cache, SimpleMeterRegistry()), file, pause = 0.seconds)
        rooms.crawlExams()

        time += 24.hours.inWholeMilliseconds
        date = "20-12-2026"
        fail = true
        assertEquals(true, rooms.crawlExams())
        // Первая загрузка, сбой и повтор. Смотрим через peek: getExamSchedule догрузил бы новое сам.
        assertEquals(3, calls)
        assertEquals(ExamScheduleState.NotYet(LocalDate(2026, 12, 20)), cache.peek("exams:1:Z9_TEST_NONEXISTENT", ExamScheduleState.serializer()))
    }

    @Test
    fun `обход дожидается медленного МАДИ, даже если прежнее расписание в кэше есть`() = runBlocking {
        val group = Group(1, "Z9_TEST_NONEXISTENT")
        var time = 0L
        val cache = CacheService(SimpleMeterRegistry()) { time }
        cache.getOrLoad("groups", 1000.hours) { listOf(group) }
        cache.seed("schedule:1:Z9_TEST_NONEXISTENT", week("999z"))
        time += 24.hours.inWholeMilliseconds
        val finished = AtomicInteger()
        val api = MadiApi(HttpClient(MockEngine {
            // Дольше STALE_WAIT: пользователю уже отдали бы прежнее.
            delay(CacheService.STALE_WAIT + 500.milliseconds)
            finished.incrementAndGet()
            respondOk("<html>Пусто</html>")
        }))
        RoomIndex(MadiService(api, cache, SimpleMeterRegistry()), file, pause = 0.seconds).crawl()

        // Запрос ушёл, и обход вернулся уже после ответа.
        assertEquals(1, finished.get())
    }

    @Test
    fun `прежние расписания из кэша при сбое не публикуются под сегодняшней датой`() = runBlocking {
        val group = Group(1, "Z9_TEST_NONEXISTENT")
        var time = 0L
        val cache = CacheService(SimpleMeterRegistry()) { time }
        cache.getOrLoad("groups", 1000.hours) { listOf(group) }
        cache.seed("schedule:1:Z9_TEST_NONEXISTENT", week("999z"))
        time += 24.hours.inWholeMilliseconds
        val rooms = RoomIndex(offlineMadi(cache), file, pause = 0.seconds)
        rooms.save(good)
        rooms.load()

        rooms.crawl()

        assertEquals(good.builtAt, rooms.snapshot?.builtAt)
    }

    @Test
    fun `подтверждённое снятие переживает вытеснение записи из кэша за время обхода`() = runBlocking {
        index(emptyList()).save(good)
        val group = Group(1, "Z9_TEST_NONEXISTENT")
        val other = Group(2, "Z9_OTHER")
        var time = 0L
        val cache = CacheService(SimpleMeterRegistry()) { time }
        cache.getOrLoad("groups", 1000.hours) { listOf(group, other) }
        var evict = false
        val api = MadiApi(HttpClient(MockEngine {
            // Первым за обход спрашивают group: к запросу other его запись уже в кэше.
            if (evict && cache.isEmptyConfirmed("schedule:1:Z9_TEST_NONEXISTENT")) repeat(10_001) { i -> cache.getOrLoad("z9:$i", 1000.hours) { i } }
            respondOk("<html>Пусто</html>")
        }))
        val rooms = RoomIndex(MadiService(api, cache, SimpleMeterRegistry()), file, pause = 0.seconds)
        rooms.load()
        rooms.crawl()
        time += CacheService.EMPTY_GRACE.inWholeMilliseconds
        evict = true
        // Пустота other началась позже и не подтверждена.
        cache.invalidate("schedule:2:Z9_OTHER")
        rooms.crawl()
        assertEquals(false, cache.isEmptyConfirmed("schedule:1:Z9_TEST_NONEXISTENT"))
        assertEquals(WeekSchedule(emptyList()), rooms.snapshot?.groups?.get(group))
    }

    @Test
    fun `группа, получившая чужой прежний id и не ответившая, не получает чужое расписание`() = runBlocking {
        val groups = listOf(Group(1, "Z9_A"), Group(2, "Z9_NEW"))
        val index = index(groups, mapOf(groups[0] to week("111z")))
        index.save(ScheduleSnapshot(mapOf(groups[0] to week("999z"), Group(2, "Z9_OLD") to week("888z")), good.builtAt))
        index.load()

        index.crawl()

        assertEquals(emptyList(), index.search("888z", 5))
    }

    @Test
    fun `битый файл снимка не роняет загрузку и оставляет индекс несобранным`() {
        val writer = index(emptyList())
        writer.save(good)
        val bytes = file.readBytes()

        for (broken in listOf(bytes.copyOf(bytes.size / 2), "не gzip".toByteArray(), ByteArray(0))) {
            file.writeBytes(broken)
            val restarted = index(emptyList())
            restarted.load()
            assertNull(restarted.search("999z", 5))
            assertNull(restarted.snapshot)
        }
    }
}
