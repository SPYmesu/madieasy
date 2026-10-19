package su.spyme.madieasy.server.cache

import io.micrometer.core.instrument.Gauge
import io.micrometer.core.instrument.MeterRegistry
import io.micrometer.core.instrument.Timer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

/**
 * In-memory кэш с TTL на каждую запись, потокобезопасный.
 * `getOrLoad` гарантирует, что под один и тот же ключ параллельные
 * запросы не запустят несколько загрузчиков — выполнится один, остальные
 * подождут результата.
 *
 * Пишет метрики Prometheus в [MeterRegistry]:
 *
 * - `cache_hits_total{prefix}` — попадания в кэш. Префикс — это часть
 *   ключа до двоеточия: `schedule:123` → `schedule`.
 * - `cache_misses_total{prefix}` — промахи (первая загрузка и обновления
 *   после истечения TTL).
 * - `cache_loads_seconds_*{prefix,outcome}` — гистограмма времени
 *   загрузки с outcome=ok|error. По ней видно, «МАДИ тормозит» это или
 *   «МАДИ отвечает ошибкой».
 * - `cache_invalidations_total{prefix}` — ручные сбросы кэша.
 * - `cache_stale_served_total{prefix}` — загрузка упала, отдали протухшую запись.
 * - `cache_size` — gauge с текущим количеством записей.
 */
class CacheService(
    private val registry: MeterRegistry,
) {

    private data class Entry<T>(val value: T, val expiresAtMillis: Long)

    // Ключи частично задаёт клиент (`schedule:<любой id>`), поэтому кэш — LRU с
    // потолком: перебор id вытесняет давно не нужные записи, а не растит кучу.
    // Протухшие записи не удаляются сразу — по ним отдаём данные, когда МАДИ лежит.
    private val store = object : LinkedHashMap<String, Entry<*>>(256, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Entry<*>>) = size > MAX_ENTRIES
    }
    private val keyMutexes = mutableMapOf<String, Mutex>()
    private val globalMutex = Mutex()

    init {
        // Gauge живой — Micrometer сам вызовет .size при каждом скрейпе,
        // никакого таймера крутить не нужно.
        Gauge.builder("cache_size") { synchronized(store) { store.size.toDouble() } }
            .description("Сколько записей сейчас лежит в кэше (по всем префиксам)")
            .register(registry)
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
                registry.counter("cache_hits_total", "prefix", prefix).increment()
                return entry.value as T
            }
        }
        registry.counter("cache_misses_total", "prefix", prefix).increment()
        // Медленный путь — берём mutex именно по этому ключу, чтобы
        // параллельные запросы не запустили loader дважды.
        val mutex = globalMutex.withLock {
            keyMutexes.getOrPut(key) { Mutex() }
        }
        try {
            return loadLocked(key, ttl, prefix, mutex, loader)
        } finally {
            // Мьютекс нужен только на время загрузки: иначе карта растёт на каждый
            // когда-либо запрошенный ключ. Если кто-то успел взять ссылку и ещё не
            // встал в очередь, в худшем случае загрузка пройдёт дважды.
            withContext(NonCancellable) {
                globalMutex.withLock {
                    if (!mutex.isLocked && keyMutexes[key] === mutex) keyMutexes.remove(key)
                }
            }
        }
    }

    private suspend fun <T : Any> loadLocked(
        key: String,
        ttl: Duration,
        prefix: String,
        mutex: Mutex,
        loader: suspend () -> T,
    ): T {
        return mutex.withLock {
            // После захвата mutex ещё раз проверяем кэш: пока мы ждали,
            // другая корутина могла уже всё загрузить и положить.
            @Suppress("UNCHECKED_CAST")
            val stale = synchronized(store) {
                val entry = store[key]
                if (entry != null && entry.expiresAtMillis > now()) {
                    registry.counter("cache_hits_total", "prefix", prefix).increment()
                    return@withLock entry.value as T
                }
                entry
            }
            val loaded = try {
                timedLoad(prefix) { loader() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (stale == null) throw e
                // МАДИ не ответил — отдаём прошлое значение: устаревшие данные лучше ошибки,
                // по ним работают и webapp, и приложения, когда сайт МАДИ лежит. Следующая
                // попытка — через STALE_RETRY: иначе каждый запрос ждал бы таймаут МАДИ заново.
                registry.counter("cache_stale_served_total", "prefix", prefix).increment()
                synchronized(store) {
                    store[key] = Entry(stale.value, now() + minOf(ttl, STALE_RETRY).inWholeMilliseconds)
                }
                @Suppress("UNCHECKED_CAST")
                return@withLock stale.value as T
            }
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
            registry.counter("cache_invalidations_total", "prefix", prefix).increment()
        }
    }

    private suspend inline fun <T> timedLoad(prefix: String, block: () -> T): T {
        val sample = Timer.start(registry)
        return try {
            val result = block()
            sample.stop(registry.timer("cache_loads_seconds", "prefix", prefix, "outcome", "ok"))
            result
        } catch (e: Throwable) {
            sample.stop(registry.timer("cache_loads_seconds", "prefix", prefix, "outcome", "error"))
            throw e
        }
    }

    private fun now(): Long = System.currentTimeMillis()

    internal companion object {
        val STALE_RETRY = 1.minutes

        // Живых ключей несколько тысяч (группы × расписание и экзамены, преподаватели).
        const val MAX_ENTRIES = 10_000
    }
}
