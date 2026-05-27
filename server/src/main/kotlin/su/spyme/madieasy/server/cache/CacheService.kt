package su.spyme.madieasy.server.cache

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.time.Duration

/**
 * Thread-safe in-memory cache with per-entry TTL.
 * `getOrLoad` deduplicates concurrent loads of the same key.
 */
class CacheService {

    private data class Entry<T>(val value: T, val expiresAtMillis: Long)

    private val store = mutableMapOf<String, Entry<*>>()
    private val keyMutexes = mutableMapOf<String, Mutex>()
    private val globalMutex = Mutex()

    suspend fun <T : Any> getOrLoad(
        key: String,
        ttl: Duration,
        loader: suspend () -> T,
    ): T {
        // Fast path: cached and fresh
        @Suppress("UNCHECKED_CAST")
        synchronized(store) {
            val entry = store[key]
            if (entry != null && entry.expiresAtMillis > now()) {
                return entry.value as T
            }
        }
        // Slow path: load under per-key lock
        val mutex = globalMutex.withLock {
            keyMutexes.getOrPut(key) { Mutex() }
        }
        return mutex.withLock {
            // Re-check after acquiring the lock
            @Suppress("UNCHECKED_CAST")
            synchronized(store) {
                val entry = store[key]
                if (entry != null && entry.expiresAtMillis > now()) {
                    return@withLock entry.value as T
                }
            }
            val loaded = loader()
            synchronized(store) {
                store[key] = Entry(loaded, now() + ttl.inWholeMilliseconds)
            }
            loaded
        }
    }

    fun invalidate(key: String) {
        synchronized(store) { store.remove(key) }
    }

    fun invalidateAll() {
        synchronized(store) { store.clear() }
    }

    private fun now(): Long = System.currentTimeMillis()
}
