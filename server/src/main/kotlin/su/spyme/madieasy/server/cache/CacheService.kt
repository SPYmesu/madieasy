package su.spyme.madieasy.server.cache

import io.micrometer.core.instrument.Gauge
import io.micrometer.core.instrument.MeterRegistry
import io.micrometer.core.instrument.Timer
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.time.Duration

/**
 * In-memory кэш с TTL на каждую запись, потокобезопасный.
 * `getOrLoad` гарантирует, что под один и тот же ключ параллельные
 * запросы не запустят несколько загрузчиков — выполнится один, остальные
 * подождут результата.
 *
 * Если передан [MeterRegistry], отдаёт метрики Prometheus:
 *
 * - `cache_hits_total{prefix}` — попадания в кэш. Префикс — это часть
 *   ключа до двоеточия: `schedule:123` → `schedule`.
 * - `cache_misses_total{prefix}` — промахи (первая загрузка и обновления
 *   после истечения TTL).
 * - `cache_loads_seconds_*{prefix,outcome}` — гистограмма времени
 *   загрузки с outcome=ok|error. По ней видно, «МАДИ тормозит» это или
 *   «МАДИ отвечает ошибкой».
 * - `cache_invalidations_total{prefix}` — ручные сбросы кэша.
 * - `cache_size` — gauge с текущим количеством записей.
 */
class CacheService(
    private val registry: MeterRegistry? = null,
) {

    private data class Entry<T>(val value: T, val expiresAtMillis: Long)

    private val store = mutableMapOf<String, Entry<*>>()
    private val keyMutexes = mutableMapOf<String, Mutex>()
    private val globalMutex = Mutex()

    init {
        // Gauge живой — Micrometer сам вызовет .size при каждом скрейпе,
        // никакого таймера крутить не нужно.
        if (registry != null) {
            Gauge.builder("cache_size") { synchronized(store) { store.size.toDouble() } }
                .description("Сколько записей сейчас лежит в кэше (по всем префиксам)")
                .register(registry)
        }
    }

    suspend fun <T : Any> getOrLoad(
        key: String,
        ttl: Duration,
        loader: suspend () -> T,
    ): T {
        val prefix = key.substringBefore(':')
        // Быстрый путь: значение есть и не протухло.
        @Suppress("UNCHECKED_CAST")
        synchronized(store) {
            val entry = store[key]
            if (entry != null && entry.expiresAtMillis > now()) {
                registry?.counter("cache_hits_total", "prefix", prefix)?.increment()
                return entry.value as T
            }
        }
        registry?.counter("cache_misses_total", "prefix", prefix)?.increment()
        // Медленный путь — берём mutex именно по этому ключу, чтобы
        // параллельные запросы не запустили loader дважды.
        val mutex = globalMutex.withLock {
            keyMutexes.getOrPut(key) { Mutex() }
        }
        return mutex.withLock {
            // После захвата mutex ещё раз проверяем кэш: пока мы ждали,
            // другая корутина могла уже всё загрузить и положить.
            @Suppress("UNCHECKED_CAST")
            synchronized(store) {
                val entry = store[key]
                if (entry != null && entry.expiresAtMillis > now()) {
                    registry?.counter("cache_hits_total", "prefix", prefix)?.increment()
                    return@withLock entry.value as T
                }
            }
            val loaded = timedLoad(prefix) { loader() }
            synchronized(store) {
                store[key] = Entry(loaded, now() + ttl.inWholeMilliseconds)
            }
            loaded
        }
    }

    fun invalidate(key: String) {
        val removed = synchronized(store) { store.remove(key) != null }
        if (removed) {
            val prefix = key.substringBefore(':')
            registry?.counter("cache_invalidations_total", "prefix", prefix)?.increment()
        }
    }

    fun invalidateAll() {
        val cleared = synchronized(store) {
            val n = store.size
            store.clear()
            n
        }
        // Помечаем синтетическим prefix=all — тогда один и тот же счётчик
        // годится и для «ручного сброса всего», и для «снятия по
        // конкретной задаче», и панели в Grafana не приходится плодить.
        if (cleared > 0) {
            registry?.counter("cache_invalidations_total", "prefix", "all")?.increment(cleared.toDouble())
        }
    }

    private suspend inline fun <T> timedLoad(prefix: String, block: () -> T): T {
        val r = registry ?: return block()
        val sample = Timer.start(r)
        return try {
            val result = block()
            sample.stop(r.timer("cache_loads_seconds", "prefix", prefix, "outcome", "ok"))
            result
        } catch (e: Throwable) {
            sample.stop(r.timer("cache_loads_seconds", "prefix", prefix, "outcome", "error"))
            throw e
        }
    }

    private fun now(): Long = System.currentTimeMillis()
}
