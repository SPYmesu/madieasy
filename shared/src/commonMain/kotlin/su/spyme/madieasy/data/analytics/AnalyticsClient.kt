package su.spyme.madieasy.data.analytics

import io.ktor.client.HttpClient
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.contentType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.withLock
import kotlinx.datetime.Clock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/**
 * Batched best-effort telemetry client used by mobile and (via a JS twin)
 * webapp clients to push anonymised error + event records to the server's
 * `/api/_events` endpoint. The server further hardens / labels them.
 *
 * Design choices:
 * - **In-memory queue only.** Network drop = events lost. Persisting to disk
 *   was rejected because the only failure case is "your phone is offline
 *   right now" — replay an hour later doesn't add insight worth the disk
 *   churn or the IO complexity in `:shared`.
 * - **Bounded queue (100 events).** Oldest events are dropped on overflow so
 *   one minute of buggy code can't keep eating memory.
 * - **Flush triggers:** time (every 30 s while events are present) OR threshold
 *   (50 events accumulated) OR external `flushNow()` (e.g. on app background).
 * - **Opt-out flushes the queue.** When the user toggles privacy off in
 *   Settings we drop whatever's pending — sending it after the user said
 *   "no" would defeat the toggle.
 *
 * Constructor takes a pre-built HttpClient because the same `:shared`
 * already owns one for MadiApi, and the mobile/webapp creators set
 * `expectSuccess = false` (we don't care about response details, only
 * about "did the call return").
 */
class AnalyticsClient(
    private val httpClient: HttpClient,
    private val endpoint: String,
    private val app: String,
    private val appVersion: String,
    private val buildNumber: String,
    private val platform: String,
    private val anonymousId: String,
    initiallyEnabled: Boolean = true,
) {
    companion object {
        const val MAX_QUEUE = 100
        const val FLUSH_THRESHOLD = 50
        const val FLUSH_INTERVAL_MS = 30_000L
        const val MAX_BATCH_SIZE = 50

        private const val MAX_MSG = 1024
        private const val MAX_STACK = 4096
    }

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val mutex = Mutex()
    private val queue = ArrayDeque<AnalyticsEvent>()

    @Volatile private var enabled: Boolean = initiallyEnabled

    /** Pinged when the queue crosses [FLUSH_THRESHOLD] or `flushNow()` is called. */
    private val flushTrigger = Channel<Unit>(Channel.CONFLATED)

    init {
        scope.launch {
            while (isActive) {
                // Either the threshold tripped (CONFLATED channel collapses
                // multiple events into a single wake-up) or 30 s elapsed.
                withTimeoutOrNull(FLUSH_INTERVAL_MS) { flushTrigger.receive() }
                runCatching { flushNow() }
            }
        }
    }

    fun event(name: String, screen: String? = null, extra: Map<String, JsonElement>? = null) {
        if (!enabled) return
        enqueue(
            AnalyticsEvent(
                kind = "event",
                app = app,
                appVersion = appVersion,
                buildNumber = buildNumber,
                platform = platform,
                anonymousId = anonymousId,
                ts = Clock.System.now().toEpochMilliseconds(),
                screen = screen,
                name = name,
                extra = extra?.takeIf { it.isNotEmpty() }?.let { JsonObject(it) },
            )
        )
    }

    fun error(error: Throwable, screen: String? = null, extra: Map<String, JsonElement>? = null) {
        if (!enabled) return
        // `t::class.simpleName` is null on Kotlin/Native for anonymous lambdas;
        // fall back to qualifiedName, then to the toString head.
        val errorClass = error::class.qualifiedName
            ?: error::class.simpleName
            ?: error.toString().substringBefore(':').ifEmpty { "Unknown" }
        enqueue(
            AnalyticsEvent(
                kind = "error",
                app = app,
                appVersion = appVersion,
                buildNumber = buildNumber,
                platform = platform,
                anonymousId = anonymousId,
                ts = Clock.System.now().toEpochMilliseconds(),
                screen = screen,
                errorClass = errorClass.take(80),
                errorMessage = error.message?.take(MAX_MSG),
                stackTrace = error.stackTraceToString().take(MAX_STACK),
                extra = extra?.takeIf { it.isNotEmpty() }?.let { JsonObject(it) },
            )
        )
    }

    private fun enqueue(e: AnalyticsEvent) {
        scope.launch {
            val needFlush = mutex.withLock {
                if (queue.size >= MAX_QUEUE) queue.removeFirst()
                queue.add(e)
                queue.size >= FLUSH_THRESHOLD
            }
            if (needFlush) flushTrigger.trySend(Unit)
        }
    }

    /**
     * Drain the queue into one HTTP POST. Safe to call repeatedly — empty
     * queue is a no-op. Network failure drops the batch silently (events
     * are not re-queued because that would risk infinite-loop on a hard
     * outage). Called by the time/threshold loop and by callers that know
     * a flush window is appropriate (e.g. app `onPause()`).
     */
    suspend fun flushNow() {
        val batch = mutex.withLock {
            if (queue.isEmpty()) return
            val out = if (queue.size > MAX_BATCH_SIZE) {
                buildList { repeat(MAX_BATCH_SIZE) { add(queue.removeFirst()) } }
            } else {
                val full = queue.toList()
                queue.clear()
                full
            }
            out
        }
        // Temporary verbose debug print so logcat exposes why analytics
        // events aren't reaching the server. Drop once we're sure delivery
        // is reliable.
        try {
            val resp = httpClient.post(endpoint) {
                contentType(ContentType.Application.Json)
                setBody(json.encodeToString(kotlinx.serialization.builtins.ListSerializer(AnalyticsEvent.serializer()), batch))
            }
            println("MadiAnalytics: POST $endpoint -> ${resp.status} batch=${batch.size}")
        } catch (e: Throwable) {
            println("MadiAnalytics: POST $endpoint FAILED batch=${batch.size} -- ${e::class.simpleName}: ${e.message}")
        }
    }

    /** Opt-out: stop accepting new events and drop whatever's pending. */
    fun disable() {
        enabled = false
        scope.launch {
            mutex.withLock { queue.clear() }
        }
    }

    /** Opt-in (or back in). */
    fun enable() {
        enabled = true
    }

    fun isEnabled(): Boolean = enabled

    /** Tears down the background flush coroutine. Call when the app is shutting down. */
    fun shutdown() {
        scope.cancel()
    }
}

