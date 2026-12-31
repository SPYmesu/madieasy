package su.spyme.madieasy.server.cache

import io.micrometer.core.instrument.Gauge
import io.micrometer.core.instrument.MeterRegistry
import io.micrometer.core.instrument.Timer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import org.slf4j.LoggerFactory
import su.spyme.madieasy.data.network.MadiApiException
import su.spyme.madieasy.data.network.MadiNetworkException
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * In-memory кэш с TTL на каждую запись, потокобезопасный.
 * `getOrLoad` гарантирует, что под один и тот же ключ параллельные
 * запросы не запустят несколько загрузчиков — выполнится один, остальные
 * подождут результата.
 *
 * Записи, загруженные с сериализатором, переживают перезапуск: [save] пишет
 * их в файл, [load] поднимает при старте. Без этого рестарт, пока МАДИ лежит,
 * оставил бы экземпляр без данных.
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
 * - `cache_stale_served_total{prefix}` — загрузка упала, не уложилась в
 *   [STALE_WAIT] или МАДИ недавно не отвечал, отдали протухшую запись.
 * - `cache_size` — gauge с текущим количеством записей.
 */
class CacheService(
    private val registry: MeterRegistry,
    /** Текущее время в миллисекундах; подменяется в тестах. */
    private val clock: () -> Long = System::currentTimeMillis,
) {

    /**
     * [value] null — запись поднята из файла и ещё не разобрана: лежит в [json]. [empty] –
     * МАДИ отвечает по этому ключу пустым; null – последний ответ был непустым.
     */
    private class Entry(
        val value: Any?,
        val expiresAtMillis: Long,
        val empty: EmptySpan?,
        val serializer: KSerializer<*>?,
        /** Когда МАДИ отдал само значение; у протухшей записи, которую держим при сбое, – прежнее время. */
        val loadedAt: Long?,
        val json: JsonElement? = null,
        /** Обновить значение в последний раз не вышло. */
        val failed: Boolean = false,
    )

    /**
     * Значение и когда МАДИ его отдал – одним снимком записи. [failed] – свежее МАДИ не дал: сбой,
     * пауза после него или страница техработ. Обычное обновление в фоне им не считается.
     */
    class Cached<T>(val value: T, val loadedAt: Long?, val failed: Boolean) {
        /** Не свежее, а насколько старое – неизвестно: запись из файла, где времени загрузки ещё не было. */
        val undated get() = failed && loadedAt == null
    }

    /** Первый и последний из идущих подряд пустых ответов. Сбои между ними ничего не подтверждают. */
    @Serializable
    private class EmptySpan(val first: Long, val last: Long) {
        /** Дольше EMPTY_GRACE: это уже не техработы. */
        val confirmed get() = last - first >= EMPTY_GRACE.inWholeMilliseconds
    }

    @Serializable
    private class Saved(val expiresAt: Long, val value: JsonElement, val empty: EmptySpan? = null, val loadedAt: Long? = null, val failed: Boolean = false)

    private val log = LoggerFactory.getLogger(CacheService::class.java)

    // Ключи частично задаёт клиент (`schedule:<любой id>`), поэтому кэш — LRU с
    // потолком: перебор id вытесняет давно не нужные записи, а не растит кучу.
    // Протухшие записи не удаляются сразу — по ним отдаём данные, когда МАДИ лежит.
    private val store = object : LinkedHashMap<String, Entry>(256, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Entry>) = size > MAX_ENTRIES
    }
    private val keyMutexes = mutableMapOf<String, Mutex>()
    private val globalMutex = Mutex()

    /** Загрузки, которые запрос перестал ждать: доживают сами и кладут ответ в кэш. */
    private val background = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /**
     * До этого момента МАДИ считается лежащим: протухшие записи отдаются сразу,
     * без запроса, который висел бы до таймаута. 0 — МАДИ отвечает.
     */
    // без CAS – два запроса могут одновременно пойти пробными, это не страшно.
    @Volatile
    private var upstreamDownUntil = 0L

    init {
        // Gauge живой — Micrometer сам вызовет .size при каждом скрейпе,
        // никакого таймера крутить не нужно.
        Gauge.builder("cache_size") { synchronized(store) { store.size.toDouble() } }
            .description("Сколько записей сейчас лежит в кэше (по всем префиксам)")
            .register(registry)
    }

    /**
     * [serializer] задан — запись попадает в файл [save] и переживает перезапуск. [isEmpty] – так
     * разбирается страница техработ с кодом 200: известное таким ответом не затираем
     * EMPTY_GRACE (дольше – МАДИ и правда всё снял), а сам он живёт EMPTY_TTL, а не [ttl].
     */
    suspend fun <T : Any> getOrLoad(
        key: String,
        ttl: Duration,
        serializer: KSerializer<T>? = null,
        isEmpty: (T) -> Boolean = { false },
        loader: suspend () -> T,
    ): T = getCached(key, ttl, serializer, isEmpty, loader = loader).value

    /**
     * [getOrLoad] вместе с временем загрузки: отдельное чтение могло бы взять его уже от новой записи.
     * [awaitFresh] – ждать МАДИ до конца, а не STALE_WAIT: для обходов, которым важен исход обновления.
     */
    suspend fun <T : Any> getCached(
        key: String,
        ttl: Duration,
        serializer: KSerializer<T>? = null,
        isEmpty: (T) -> Boolean = { false },
        awaitFresh: Boolean = false,
        loader: suspend () -> T,
    ): Cached<T> {
        val prefix = key.substringBefore(':')
        // Быстрый путь: значение есть и не протухло.
        val stale = synchronized(store) {
            val entry = current(key, serializer)
            if (entry != null && entry.expiresAtMillis > now()) {
                registry.counter("cache_hits_total", "prefix", prefix).increment()
                return entry.cached()
            }
            entry
        }
        registry.counter("cache_misses_total", "prefix", prefix).increment()
        // Медленный путь — берём mutex именно по этому ключу, чтобы
        // параллельные запросы не запустили loader дважды.
        val mutex = globalMutex.withLock {
            keyMutexes.getOrPut(key) { Mutex() }
        }
        if (stale == null || awaitFresh) return load(key, ttl, prefix, serializer, mutex, isEmpty, loader)
        // Есть протухшая запись: медленный МАДИ не должен держать запрос. Пока ключ уже
        // грузится, отдаём старое сразу; сами ждём загрузку не дольше STALE_WAIT, дальше
        // она идёт в фоне и обновит кэш, когда МАДИ наконец ответит.
        if (!mutex.isLocked) {
            val loading = background.async { load(key, ttl, prefix, serializer, mutex, isEmpty, loader) }
            withTimeoutOrNull(STALE_WAIT) { loading.await() }?.let { return it }
        }
        registry.counter("cache_stale_served_total", "prefix", prefix).increment()
        return stale.cached()
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> Entry.cached(failed: Boolean = this.failed) = Cached(value as T, loadedAt, failed)

    private suspend fun <T : Any> load(
        key: String,
        ttl: Duration,
        prefix: String,
        serializer: KSerializer<T>?,
        mutex: Mutex,
        isEmpty: (T) -> Boolean,
        loader: suspend () -> T,
    ): Cached<T> {
        try {
            return loadLocked(key, ttl, prefix, serializer, mutex, isEmpty, loader)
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
        serializer: KSerializer<T>?,
        mutex: Mutex,
        isEmpty: (T) -> Boolean,
        loader: suspend () -> T,
    ): Cached<T> {
        return mutex.withLock {
            // После захвата mutex ещё раз проверяем кэш: пока мы ждали,
            // другая корутина могла уже всё загрузить и положить.
            val stale = synchronized(store) {
                val entry = current(key, serializer)
                if (entry != null && entry.expiresAtMillis > now()) {
                    registry.counter("cache_hits_total", "prefix", prefix).increment()
                    return@withLock entry.cached()
                }
                entry
            }
            if (upstreamDownUntil != 0L) {
                // МАДИ недавно не ответил — не ждём таймаут на каждом ключе. Раз в
                // STALE_RETRY один запрос идёт пробным, остальные — на старых данных,
                // а без них сразу ошибка: маршрут уйдёт на свой резерв (снимок групп).
                if (now() < upstreamDownUntil) {
                    if (stale == null) throw MadiNetworkException(IllegalStateException("МАДИ недавно не ответил"))
                    registry.counter("cache_stale_served_total", "prefix", prefix).increment()
                    return@withLock stale.cached(failed = true)
                }
                upstreamDownUntil = now() + STALE_RETRY.inWholeMilliseconds
            }
            val loaded = try {
                timedLoad(prefix) { loader() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                // Только настоящий сетевой сбой: на 403/5xx МАДИ отвечает за доли секунды, ждать
                // нечего, а 500 он отдаёт и на несуществующую выборку календаря — одна такая
                // выключала бы минуту все ключи без кэша.
                if (e is MadiNetworkException && e.cause !is MadiApiException) {
                    upstreamDownUntil = now() + STALE_RETRY.inWholeMilliseconds
                }
                if (stale == null) throw e
                // МАДИ не ответил — отдаём прошлое значение: устаревшие данные лучше ошибки,
                // по ним работают и webapp, и приложения, когда сайт МАДИ лежит. Следующая
                // попытка — через STALE_RETRY: иначе каждый запрос ждал бы таймаут МАДИ заново.
                registry.counter("cache_stale_served_total", "prefix", prefix).increment()
                synchronized(store) {
                    store[key] = Entry(stale.value, now() + minOf(ttl, STALE_RETRY).inWholeMilliseconds, stale.empty, serializer, stale.loadedAt, failed = true)
                }
                return@withLock stale.cached(failed = true)
            }
            upstreamDownUntil = 0L
            // Срок – от первого пустого ответа, а не от последнего удачного: запись могли долго не спрашивать.
            val empty = if (isEmpty(loaded)) EmptySpan(stale?.empty?.first ?: now(), now()) else null
            val keep = empty != null && stale != null && !empty.confirmed
            @Suppress("UNCHECKED_CAST")
            val value = if (keep) stale!!.value as T else loaded
            val expiresAt = now() + (if (empty != null) minOf(ttl, EMPTY_TTL) else ttl).inWholeMilliseconds
            // Известное держим против пустого ответа – это тоже не свежее значение.
            val entry = Entry(value, expiresAt, empty, serializer, if (keep) stale!!.loadedAt else now(), failed = keep && !isEmpty(value))
            synchronized(store) { store[key] = entry }
            entry.cached()
        }
    }

    /**
     * Запись по ключу; поднятую из файла разбирает [serializer] при первом обращении.
     * Не разобралась (сменились модели) — считаем, что записи нет. Вызывать под `store`.
     */
    private fun current(key: String, serializer: KSerializer<*>?): Entry? {
        val entry = store[key] ?: return null
        if (entry.value != null) return entry
        val value = serializer?.let { s -> runCatching { json.decodeFromJsonElement(s, entry.json!!) }.getOrNull() }
        if (value == null) {
            store.remove(key)
            return null
        }
        return Entry(value, entry.expiresAtMillis, entry.empty, serializer, entry.loadedAt, failed = entry.failed).also { store[key] = it }
    }

    /** Последнее известное значение по ключу, даже протухшее; null – нет. */
    @Suppress("UNCHECKED_CAST")
    fun <T : Any> peek(key: String, serializer: KSerializer<T>): T? =
        synchronized(store) { current(key, serializer)?.value as T? }

    /** По ключу ничего нет, и МАДИ это подтвердил: пустые ответы шли дольше EMPTY_GRACE. */
    fun isEmptyConfirmed(key: String): Boolean = synchronized(store) { store[key]?.empty?.confirmed == true }

    fun invalidate(key: String) {
        val removed = synchronized(store) { store.remove(key) != null }
        if (removed) {
            val prefix = key.substringBefore(':')
            registry.counter("cache_invalidations_total", "prefix", prefix).increment()
        }
    }

    /** Через временный файл: при падении посреди записи остаётся прежний снимок. */
    fun save(file: File) {
        val entries = synchronized(store) { store.entries.map { it.key to it.value } }
        val saved = entries.mapNotNull { (key, e) ->
            @Suppress("UNCHECKED_CAST")
            val value = e.json ?: (e.serializer as KSerializer<Any>?)?.let { s ->
                runCatching { json.encodeToJsonElement(s, e.value!!) }.getOrNull()
            }
            value?.let { key to Saved(e.expiresAtMillis, it, e.empty, e.loadedAt, e.failed) }
        }.toMap()
        runCatching {
            val tmp = File(file.path + ".tmp")
            GZIPOutputStream(tmp.outputStream()).bufferedWriter().use { it.write(json.encodeToString(saved)) }
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        }.onFailure { log.warn("Не сохранил кэш в $file: ${it.message}") }
    }

    fun load(file: File) {
        if (!file.isFile) return
        runCatching { json.decodeFromString<Map<String, Saved>>(GZIPInputStream(file.inputStream()).bufferedReader().use { it.readText() }) }
            .onSuccess { saved ->
                synchronized(store) {
                    // В прежних файлах времени загрузки нет: такие записи сразу перепроверяем, а до ответа МАДИ свежими не считаем.
                    saved.forEach { (key, s) ->
                        val dated = s.loadedAt != null
                        store[key] = Entry(null, if (dated) s.expiresAt else 0, s.empty, null, s.loadedAt, s.value, s.failed || !dated)
                    }
                }
                log.info("Кэш: поднял ${saved.size} записей из $file")
            }
            .onFailure { log.warn("Не прочитал кэш $file: ${it.message}") }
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

    private fun now(): Long = clock()

    internal companion object {
        val STALE_RETRY = 1.minutes

        /** Не минута: летом пусты расписания всех групп, а тик уведомлений спрашивает их ежеминутно. */
        val EMPTY_TTL = 10.minutes

        /** Техработы дольше не идут, а по снятому расписанию бот слал бы напоминания всё лето. */
        val EMPTY_GRACE = 3.days

        /** Сколько запрос с протухшей записью ждёт МАДИ, прежде чем ответить старым. */
        val STALE_WAIT = 2.seconds

        // Живых ключей несколько тысяч (группы × расписание и экзамены, преподаватели).
        const val MAX_ENTRIES = 10_000

        private val json = Json { ignoreUnknownKeys = true }
    }
}
