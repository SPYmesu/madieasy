package su.spyme.madieasy.server.cache

import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.serializer
import su.spyme.madieasy.data.network.MadiApiException
import su.spyme.madieasy.data.network.MadiNetworkException
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.assertFailsWith
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class CacheServiceTest {

    private val registry = SimpleMeterRegistry()
    // Ручные часы: срок записей истекает сдвигом времени, без реальных пауз.
    private val time = AtomicLong(1_000_000)
    private val cache = CacheService(registry) { time.get() }

    private fun size() = registry.get("cache_size").gauge().value()

    @Test
    fun `параллельные запросы одного ключа запускают загрузчик один раз`() = runBlocking {
        val calls = AtomicInteger()
        val release = CompletableDeferred<Unit>()

        val waiters = List(20) {
            async(Dispatchers.Default) {
                cache.getOrLoad("schedule:1", 1.hours) {
                    calls.incrementAndGet()
                    release.await()
                    "value"
                }
            }
        }
        // Пока загрузчик не отпущен, остальные запросы стоят в очереди на ключ.
        withTimeout(5.seconds) { while (calls.get() == 0) delay(5.milliseconds) }
        delay(100.milliseconds)
        release.complete(Unit)

        assertEquals(List(20) { "value" }, waiters.awaitAll())
        assertEquals(1, calls.get())
    }

    @Test
    fun `разные ключи не ждут друг друга`() = runBlocking {
        val release = CompletableDeferred<Unit>()
        val slow = async(Dispatchers.Default) { cache.getOrLoad("slow", 1.hours) { release.await(); "slow" } }

        val fast = withTimeout(5.seconds) { cache.getOrLoad("fast", 1.hours) { "fast" } }

        assertEquals("fast", fast)
        release.complete(Unit)
        assertEquals("slow", slow.await())
    }

    @Test
    fun `упавшая загрузка не оставляет записи и повторяется`() = runBlocking {
        val calls = AtomicInteger()

        assertFailsWith<IllegalStateException> {
            cache.getOrLoad("k", 1.hours) { calls.incrementAndGet(); error("МАДИ не ответил") }
        }
        assertEquals(0.0, size())

        assertEquals("ok", cache.getOrLoad("k", 1.hours) { calls.incrementAndGet(); "ok" })
        assertEquals(2, calls.get())
        assertEquals(1.0, size())
    }

    @Test
    fun `запись живёт до конца срока и грузится заново после него`() = runBlocking {
        val calls = AtomicInteger()
        suspend fun get() = cache.getOrLoad("k", 80.milliseconds) { "v${calls.incrementAndGet()}" }

        assertEquals("v1", get())
        assertEquals("v1", get())
        time.addAndGet(200)
        assertEquals("v2", get())
        assertEquals(2, calls.get())
    }

    @Test
    fun `при сбое загрузки отдаётся протухшая запись и попытка не повторяется сразу`() = runBlocking {
        val calls = AtomicInteger()
        cache.getOrLoad("k", 50.milliseconds) { "старое" }
        time.addAndGet(100)

        suspend fun failing() = cache.getOrLoad<String>("k", 1.hours) { calls.incrementAndGet(); error("МАДИ не ответил") }
        assertEquals("старое", failing())
        assertEquals("старое", failing())
        assertEquals(1, calls.get())
        // Вместе со значением – что оно старое и с какого времени.
        val cached = cache.getCached<String>("k", 1.hours) { error("не зовётся") }
        assertEquals(Triple("старое", 1_000_000L, true), Triple(cached.value, cached.loadedAt, cached.failed))
    }

    @Test
    fun `медленный МАДИ не держит запросы с протухшей записью, но обновляет кэш`() = runBlocking {
        cache.getOrLoad("weekType", 50.milliseconds) { "старое" }
        time.addAndGet(100)
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        suspend fun get() = cache.getOrLoad("weekType", 1.hours) { started.complete(Unit); release.await(); "новое" }

        val first = async(Dispatchers.Default) { get() }
        started.await()
        // Ключ уже грузится – остальные не встают в очередь за медленным МАДИ.
        assertEquals("старое", withTimeout(500.milliseconds) { get() })
        // Обычное обновление в фоне – не сбой.
        assertEquals(false, cache.getCached("weekType", 1.hours) { "не зовётся" }.failed)
        assertEquals("старое", withTimeout(CacheService.STALE_WAIT + 1.seconds) { first.await() })

        release.complete(Unit)
        withTimeout(5.seconds) { while (get() != "новое") delay(10.milliseconds) }
    }

    @Test
    fun `после сетевого сбоя другие протухшие ключи отдаются без запроса к МАДИ`() = runBlocking {
        cache.getOrLoad("a", 50.milliseconds) { "старое a" }
        cache.getOrLoad("b", 50.milliseconds) { "старое b" }
        time.addAndGet(100)
        cache.getOrLoad<String>("a", 1.hours) { throw MadiNetworkException(RuntimeException("таймаут")) }

        val calls = AtomicInteger()
        assertEquals("старое b", cache.getOrLoad("b", 1.hours) { calls.incrementAndGet(); "новое b" })
        assertEquals(0, calls.get())
    }

    @Test
    fun `после сетевого сбоя ключ без кэша падает сразу, не дожидаясь МАДИ`() = runBlocking {
        cache.getOrLoad("a", 50.milliseconds) { "старое a" }
        time.addAndGet(100)
        cache.getOrLoad<String>("a", 1.hours) { throw MadiNetworkException(RuntimeException("таймаут")) }

        val calls = AtomicInteger()
        assertFailsWith<MadiNetworkException> { cache.getOrLoad("new", 1.hours) { calls.incrementAndGet(); "новое" } }
        assertEquals(0, calls.get())
    }

    @Test
    fun `ответ МАДИ с ошибкой не выключает другие ключи`() = runBlocking {
        val http500 = MadiNetworkException(MadiApiException("HTTP 500", 500))
        assertFailsWith<MadiNetworkException> { cache.getOrLoad<String>("calendar:bad", 1.hours) { throw http500 } }

        assertEquals("данные", cache.getOrLoad("calendar:good", 1.hours) { "данные" })
    }

    @Test
    fun `сохранённый кэш поднимается в новом экземпляре`() = runBlocking {
        val file = File.createTempFile("cache", ".json.gz").apply { deleteOnExit() }
        cache.getOrLoad("fresh", 1.hours, serializer<List<String>>()) { listOf("свежее") }
        cache.getOrLoad("old", 50.milliseconds, serializer<List<String>>()) { listOf("старое") }
        cache.getOrLoad("nosave", 1.hours) { listOf("без сериализатора") }
        time.addAndGet(100)
        cache.save(file)

        val restored = CacheService(SimpleMeterRegistry()) { time.get() }.apply { load(file) }
        suspend fun get(key: String, value: String) =
            restored.getOrLoad(key, 1.hours, serializer<List<String>>()) { listOf(value) }

        assertEquals(listOf("свежее"), get("fresh", "из МАДИ"))
        assertEquals(listOf("из МАДИ"), get("nosave", "из МАДИ"))
        assertEquals(listOf("старое"), restored.getOrLoad<List<String>>("old", 1.hours, serializer()) {
            throw MadiNetworkException(RuntimeException("таймаут"))
        })
        // И то, что свежее так и не пришло, перезапуск помнит.
        restored.save(file)
        val again = CacheService(SimpleMeterRegistry()) { time.get() }.apply { load(file) }
        assertTrue(again.getCached<List<String>>("old", 1.hours, serializer()) { listOf("не зовётся") }.failed)

        // Файл прежнего формата, без времени загрузки: срок ещё не вышел, но МАДИ переспрашиваем.
        java.util.zip.GZIPOutputStream(file.outputStream()).bufferedWriter().use { it.write("""{"a":{"expiresAt":9999999999999,"value":["старое"]}}""") }
        fun legacy() = CacheService(SimpleMeterRegistry()) { time.get() }.apply { load(file) }
        assertTrue(legacy().getCached<List<String>>("a", 1.hours, serializer()) { throw MadiNetworkException(RuntimeException("таймаут")) }.undated)
        with(legacy().getCached<List<String>>("a", 1.hours, serializer()) { listOf("новое") }) {
            assertEquals(listOf("новое") to false, value to failed)
        }
    }

    @Test
    fun `перебор ключей не растит кэш выше потолка, а частый ключ остаётся`() = runBlocking {
        val hotCalls = AtomicInteger()
        suspend fun hot() = cache.getOrLoad("schedule:hot", 1.hours) { hotCalls.incrementAndGet() }

        hot()
        repeat(CacheService.MAX_ENTRIES + 500) { id ->
            cache.getOrLoad("schedule:$id", 1.hours) { "" }
            if (id % 1000 == 0) hot()
        }

        assertEquals(CacheService.MAX_ENTRIES.toDouble(), size())
        hot()
        assertEquals(1, hotCalls.get())
    }

    @Test
    fun `сброс заставляет загрузить значение заново`() = runBlocking {
        val calls = AtomicInteger()
        suspend fun get() = cache.getOrLoad("k", 1.hours) { calls.incrementAndGet() }

        get(); get()
        cache.invalidate("k")
        get()

        assertEquals(2, calls.get())
    }
}
