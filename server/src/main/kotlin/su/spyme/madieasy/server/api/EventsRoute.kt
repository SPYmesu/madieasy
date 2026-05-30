package su.spyme.madieasy.server.api

import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.application.install
import io.ktor.server.plugins.ratelimit.RateLimit
import io.ktor.server.plugins.ratelimit.RateLimitName
import io.ktor.server.plugins.ratelimit.rateLimit
import io.ktor.server.request.receiveText
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.post
import io.micrometer.core.instrument.MeterRegistry
import kotlinx.serialization.json.Json
import kotlin.time.Duration.Companion.minutes
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.slf4j.LoggerFactory
import su.spyme.madieasy.server.service.MadiService

private val log = LoggerFactory.getLogger("AppEvents")
private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }

private const val MAX_PAYLOAD_BYTES = 64 * 1024
private const val MAX_BATCH_SIZE = 50
private const val MAX_STACK_BYTES = 4 * 1024
private const val MAX_MSG_BYTES = 1024
private const val MAX_EXTRA_BYTES = 1024

// Allowed `extra` keys — anything else is silently dropped. Keep this list
// tight: free-form user input MUST NOT land in a label or a log field.
private val EXTRA_WHITELIST = setOf(
    "groupId", "groupName", "teacherId", "source", "count", "lang",
    "screen", "from", "to", "weekType",
    "network", "theme", "trigger", "outcome",
    // Product analytics: toggle state, notif knobs, schedule navigation.
    "enabled", "notifEnabled", "notifBefore", "notifFirstLesson", "notifAfterGap",
    "section", "tab",
)

// Allowed `app` values for the `app` label. Anything else collapses to "unknown"
// so a malicious client can't blow up label cardinality.
private val APP_VALUES = setOf("android", "ios", "webapp")

/**
 * Installs Ktor's RateLimit plugin with a single "app-events" limiter
 * (60 batches / minute / IP). Call from `module()` before [eventsRoutes].
 */
fun Application.configureAppEventsRateLimit() {
    install(RateLimit) {
        register(RateLimitName("app-events")) {
            rateLimiter(limit = 60, refillPeriod = 1.minutes)
            requestKey { call ->
                // Prefer X-Forwarded-For (host proxy is the only public hop)
                // so we rate-limit by real client IP, not the proxy loopback.
                call.request.headers["X-Forwarded-For"]?.substringBefore(',')?.trim()
                    ?: call.request.local.remoteHost
            }
        }
    }
}

/**
 * Batched app-side telemetry endpoint. Receives a JSON array of error/event
 * records from mobile and webapp clients. Records:
 *
 *   POST /api/_events
 *   Content-Type: application/json
 *
 *   [
 *     {
 *       "kind": "error",
 *       "app": "android",
 *       "appVersion": "0.7.3-BETA",
 *       "buildNumber": "...",
 *       "platform": "...",
 *       "anonymousId": "uuid",
 *       "ts": 1716800000000,
 *       "screen": "ScheduleScreen",
 *       "errorClass": "java.lang.NullPointerException",
 *       "errorMessage": "...",
 *       "stackTrace": "... (truncated to 4KB)",
 *       "extra": { "groupId": 1234 }
 *     },
 *     ...
 *   ]
 *
 * Rate-limited via the Ktor RateLimit plugin (60 batches / minute / IP).
 * Hardened: 64KB payload cap, 50 events / batch, stacktrace truncated to 4KB,
 * `extra` keys whitelisted, free strings clipped before logging.
 */
fun Route.eventsRoutes(registry: MeterRegistry?, service: MadiService? = null) {
    rateLimit(RateLimitName("app-events")) {
        post("/api/_events") {
            val text = call.receiveText()
            if (text.length > MAX_PAYLOAD_BYTES) {
                registry?.counter("app_events_dropped_total", "reason", "too_big")?.increment()
                call.respond(HttpStatusCode.PayloadTooLarge)
                return@post
            }

            val array: JsonArray = try {
                json.parseToJsonElement(text) as? JsonArray ?: run {
                    registry?.counter("app_events_dropped_total", "reason", "invalid")?.increment()
                    call.respond(HttpStatusCode.BadRequest, "expected JSON array")
                    return@post
                }
            } catch (_: Exception) {
                registry?.counter("app_events_dropped_total", "reason", "invalid")?.increment()
                call.respond(HttpStatusCode.BadRequest, "malformed JSON")
                return@post
            }

            if (array.size > MAX_BATCH_SIZE) {
                registry?.counter("app_events_dropped_total", "reason", "too_big")?.increment()
                call.respond(HttpStatusCode.PayloadTooLarge, "max $MAX_BATCH_SIZE events per batch")
                return@post
            }

            registry?.summary("app_events_batch_size")?.record(array.size.toDouble())

            // Look up real group names once per batch. The webapp's deep-link
            // bootstrap (?startapp=group-NNNN) stores `name = "#" + id` because
            // the URL carries only the id; that placeholder then leaks into
            // `app_started.groupName` and the dashboard splits the same group
            // into two rows ("1бИТСн3 (9959)" and "#9959 (9959)"). The
            // MadiService groups cache is 12h, so this is essentially free.
            val groupNames: Map<Int, String>? = service?.let {
                runCatching { it.getGroups().associate { g -> g.id to g.name } }.getOrNull()
            }

            var accepted = 0
            for (raw in array) {
                val obj = raw as? JsonObject ?: continue
                val resolved = healGroupName(obj, groupNames)
                val processed = processEvent(resolved, registry) ?: continue
                accepted++
                logEvent(processed)
            }
            call.respond(mapOf("accepted" to accepted, "received" to array.size))
        }
    }
}

/**
 * Writes the event with **flat** top-level fields via SLF4J MDC, so the
 * resulting JSON in Loki has `kind`, `app`, `name`, `errorClass`,
 * `groupId`, etc. directly addressable from LogQL `| json` — no nested
 * `extra.groupId` dance required. Cardinality stays bounded because the
 * fields themselves are already bounded by /api/_events validation.
 */
private fun logEvent(payload: JsonObject) {
    val mdc = mutableMapOf<String, String>()
    listOf("kind", "app", "appVersion", "platform", "screen", "name", "errorClass", "anonymousId")
        .forEach { key -> payload[key]?.jsonPrimitive?.contentOrNull?.let { mdc[key] = it } }
    (payload["extra"] as? JsonObject)?.forEach { (k, v) ->
        (v as? JsonPrimitive)?.contentOrNull?.let { mdc[k] = it }
    }
    val previous = HashMap<String, String?>(mdc.size)
    try {
        mdc.forEach { (k, v) ->
            previous[k] = org.slf4j.MDC.get(k)
            org.slf4j.MDC.put(k, v)
        }
        val msg = payload["errorMessage"]?.jsonPrimitive?.contentOrNull
            ?: payload["name"]?.jsonPrimitive?.contentOrNull
            ?: "app_event"
        log.info(msg)
    } finally {
        previous.forEach { (k, old) ->
            if (old == null) org.slf4j.MDC.remove(k) else org.slf4j.MDC.put(k, old)
        }
    }
}

private fun healGroupName(raw: JsonObject, groupNames: Map<Int, String>?): JsonObject {
    if (groupNames == null) return raw
    val extra = raw["extra"] as? JsonObject ?: return raw
    val gid = (extra["groupId"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull() ?: return raw
    val gname = (extra["groupName"] as? JsonPrimitive)?.contentOrNull
    if (gname != null && !gname.startsWith("#")) return raw
    val real = groupNames[gid] ?: return raw
    val newExtra = extra.toMutableMap()
    newExtra["groupName"] = JsonPrimitive(real)
    val newRaw = raw.toMutableMap()
    newRaw["extra"] = JsonObject(newExtra)
    return JsonObject(newRaw)
}

private fun processEvent(raw: JsonObject, registry: MeterRegistry?): JsonObject? {
    val kind = raw["kind"]?.jsonPrimitive?.contentOrNull ?: return null
    val app = raw["app"]?.jsonPrimitive?.contentOrNull
        ?.takeIf { it in APP_VALUES }
        ?: "unknown"
    val appVersion = raw["appVersion"]?.jsonPrimitive?.contentOrNull
        ?.take(32) ?: "unknown"

    return when (kind) {
        "error" -> buildError(raw, app, appVersion, registry)
        "event" -> buildEvent(raw, app, appVersion, registry)
        else -> {
            registry?.counter("app_events_dropped_total", "reason", "invalid")?.increment()
            null
        }
    }
}

private fun buildError(
    raw: JsonObject,
    app: String,
    appVersion: String,
    registry: MeterRegistry?,
): JsonObject {
    // error_class is the only field that flows into a Prometheus label, so it
    // must be cardinality-safe. Take only the FQCN portion (strip dollar signs
    // for synthetic anonymous classes), clip to 80 chars.
    val errorClass = raw["errorClass"]?.jsonPrimitive?.contentOrNull
        ?.substringBefore('$')
        ?.take(80)
        ?: "unknown"
    val screen = raw["screen"]?.jsonPrimitive?.contentOrNull
        ?.take(40) ?: "unknown"

    registry?.counter(
        "app_errors_total",
        "app", app,
        "error_class", errorClass,
        "screen", screen,
        "app_version", appVersion,
    )?.increment()

    return cleanedCopy(raw, hasStack = true)
}

private fun buildEvent(
    raw: JsonObject,
    app: String,
    appVersion: String,
    registry: MeterRegistry?,
): JsonObject {
    val name = raw["name"]?.jsonPrimitive?.contentOrNull
        ?.take(60) ?: "unknown"
    val screen = raw["screen"]?.jsonPrimitive?.contentOrNull
        ?.take(40) ?: "unknown"

    registry?.counter(
        "app_events_total",
        "app", app,
        "name", name,
        "screen", screen,
        "app_version", appVersion,
    )?.increment()

    return cleanedCopy(raw, hasStack = false)
}

/**
 * Returns a sanitised copy of the event: clipped strings, whitelisted
 * `extra` keys. Anything that's not in the schema is dropped silently
 * — explicit allowlist beats subtle exfil bugs.
 */
private fun cleanedCopy(raw: JsonObject, hasStack: Boolean): JsonObject {
    val out = mutableMapOf<String, kotlinx.serialization.json.JsonElement>()
    raw["kind"]?.let { out["kind"] = it }
    raw["app"]?.let { out["app"] = it }
    raw["appVersion"]?.let { out["appVersion"] = clipString(it, 32) }
    raw["buildNumber"]?.let { out["buildNumber"] = clipString(it, 32) }
    raw["platform"]?.let { out["platform"] = clipString(it, 64) }
    raw["anonymousId"]?.let { out["anonymousId"] = clipString(it, 64) }
    raw["ts"]?.let { out["ts"] = it }
    raw["screen"]?.let { out["screen"] = clipString(it, 40) }
    raw["name"]?.let { out["name"] = clipString(it, 60) }
    raw["errorClass"]?.let { out["errorClass"] = clipString(it, 80) }
    raw["errorMessage"]?.let { out["errorMessage"] = clipString(it, MAX_MSG_BYTES) }
    if (hasStack) {
        raw["stackTrace"]?.let { out["stackTrace"] = clipString(it, MAX_STACK_BYTES) }
    }
    raw["extra"]?.let { extra ->
        val obj = extra as? JsonObject ?: return@let
        val filtered = obj.filterKeys { it in EXTRA_WHITELIST }
        if (filtered.isNotEmpty()) {
            // Total extra payload also clipped to MAX_EXTRA_BYTES — defensive.
            val encoded = json.encodeToString(JsonObject.serializer(), JsonObject(filtered))
            if (encoded.length <= MAX_EXTRA_BYTES) {
                out["extra"] = JsonObject(filtered)
            }
        }
    }
    return JsonObject(out)
}

private fun clipString(element: kotlinx.serialization.json.JsonElement, max: Int): JsonPrimitive {
    val s = (element as? JsonPrimitive)?.contentOrNull ?: ""
    return JsonPrimitive(if (s.length <= max) s else s.substring(0, max))
}
