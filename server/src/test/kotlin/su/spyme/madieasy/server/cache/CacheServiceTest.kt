package su.spyme.madieasy.server.cache

import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class CacheServiceTest {

    private val registry = SimpleMeterRegistry()
    private val cache = CacheService(registry)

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
        delay(200.milliseconds)
        assertEquals("v2", get())
        assertEquals(2, calls.get())
    }

    @Test
    fun `при сбое загрузки отдаётся протухшая запись и попытка не повторяется сразу`() = runBlocking {
        val calls = AtomicInteger()
        cache.getOrLoad("k", 50.milliseconds) { "старое" }
        delay(100.milliseconds)

        suspend fun failing() = cache.getOrLoad<String>("k", 1.hours) { calls.incrementAndGet(); error("МАДИ не ответил") }
        assertEquals("старое", failing())
        assertEquals("старое", failing())
        assertEquals(1, calls.get())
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
