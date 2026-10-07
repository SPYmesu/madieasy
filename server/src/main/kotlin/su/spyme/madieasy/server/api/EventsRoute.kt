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

// Разрешённые ключи в поле `extra`. Всё, чего нет в этом множестве,
// тихо отбрасывается. Список держим коротким — произвольный
// пользовательский ввод НЕ должен попадать в лейблы Prometheus или
// поля лога Loki.
private val EXTRA_WHITELIST = setOf(
    "groupId", "groupName", "teacherId", "teacherName", "source", "ref", "count", "lang",
    "screen", "from", "to", "weekType",
    "network", "theme", "trigger", "outcome",
    // Продуктовая аналитика: состояние тогглов, настройки уведомлений,
    // навигация по расписанию.
    "enabled", "notifEnabled", "notifBefore", "notifFirstLesson", "notifAfterGap",
    "section", "tab",
    // Субъект расписания: заочная форма (Boolean) и выбранный преподаватель.
    "extramural", "teacher",
    // Indoor-навигация: id точек и пара корпусов маршрута.
    "navFrom", "navTo", "navBuildings", "navAccessible",
    // Новости: slug + заголовок новости и время чтения в миллисекундах.
    "newsSlug", "newsTitle", "readMs",
    // Webapp запущен с главного экрана как отдельное приложение.
    "standalone",
    // Контакт, который человек сам оставил в форме «Сообщить об ошибке».
    "contact",
)

// Событие формы «Сообщить об ошибке»: текст пользователя в errorMessage,
// приложенная диагностика — в stackTrace.
private const val BUG_REPORT_EVENT = "bug_report"

// Допустимые значения лейбла `app`. Всё остальное превращается в
// "unknown" — иначе кто-нибудь нечестный мог бы раздуть кардинальность
// метрики.
private val APP_VALUES = setOf("android", "ios", "webapp")

/**
 * Регистрирует лимитер "app-events" (60 батчей в минуту с одного IP)
 * внутри **единого** install(RateLimit) — Ktor допускает только одну
 * установку плагина на приложение, и эта функция вызывается из общего
 * блока в `module()`.
 */
fun io.ktor.server.plugins.ratelimit.RateLimitConfig.registerAppEventsLimiter() {
    register(RateLimitName("app-events")) {
        rateLimiter(limit = 60, refillPeriod = 1.minutes)
        requestKey { call ->
            // Сначала смотрим X-Forwarded-For — публичный трафик ходит
            // через proxy-хост, и без этого заголовка мы бы лимитировали
            // по IP proxy-loopback'а, а не реального клиента.
            call.request.headers["X-Forwarded-For"]?.substringBefore(',')?.trim()
                ?: call.request.local.remoteHost
        }
    }
}

/**
 * Старый интерфейс, оставлен для тестов, которым достаточно одного
 * лимитера. В проде используется [registerAppEventsLimiter] из общего
 * блока install(RateLimit).
 */
fun Application.configureAppEventsRateLimit() {
    install(RateLimit) { registerAppEventsLimiter() }
}

/**
 * Эндпоинт для пакетной телеметрии от клиентов (мобилка + WebApp).
 * Принимает JSON-массив с событиями и ошибками:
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
 *       "stackTrace": "... (обрезано до 4KB)",
 *       "extra": { "groupId": 1234 }
 *     },
 *     ...
 *   ]
 *
 * Ограничения: лимит 60 батчей в минуту на IP (Ktor RateLimit), пейлоад
 * не больше 64KB, не больше 50 событий в одном батче, стектрейс
 * обрезается до 4KB, поле `extra` фильтруется по whitelist'у, длинные
 * строки тоже обрезаются.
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

            // Один раз на батч подтягиваем словарь id → название группы.
            // Зачем: при заходе через deep-link ?startapp=group-NNNN
            // WebApp в state сохраняет {id, name: "#" + id} (имени в URL
            // нет). Этот плейсхолдер уходит в `app_started.groupName`,
            // и в дашборде «Топ групп» одна и та же группа разваливается
            // на две строки — "1бИТСн3 (9959)" и "#9959 (9959)".
            // Подмена идёт через 12-часовой кэш групп в MadiService,
            // так что накладные расходы тут практически нулевые.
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
 * Логирует событие с **плоскими** полями верхнего уровня через SLF4J MDC.
 * В Loki в итоговом JSON `kind`, `app`, `name`, `errorClass`, `groupId`
 * и прочее лежат сразу на верхнем уровне — в LogQL фильтруем через
 * `| json | groupId="..."`, не возясь с `extra.groupId`. С
 * кардинальностью всё в порядке: значения этих полей уже ограничены
 * выше в валидаторе /api/_events.
 */
private fun logEvent(payload: JsonObject) {
    val mdc = mutableMapOf<String, String>()
    // stackTrace тоже кладём в MDC: logback пишет в лог только MDC и
    // сообщение, поэтому без этого ни стектрейс падения, ни снимок
    // состояния из формы «Сообщить об ошибке» до Loki не доезжают.
    // Размер уже ограничен выше (4 КБ).
    listOf("kind", "app", "appVersion", "platform", "screen", "name", "errorClass", "anonymousId", "stackTrace")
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

/**
 * Если событие пришло с плейсхолдерным `groupName` (отсутствует или
 * начинается с «#»), подменяем имя на настоящее из словаря групп.
 * Без подмены такие события в Grafana дают «двойников» в топе групп.
 */
private fun healGroupName(raw: JsonObject, groupNames: Map<Int, String>?): JsonObject {
    if (groupNames == null) return raw
    val extra = raw["extra"] as? JsonObject ?: return raw
    val gid = (extra["groupId"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull() ?: return raw
    val gname = (extra["groupName"] as? JsonPrimitive)?.contentOrNull
    // Если имя есть и не похоже на плейсхолдер — оставляем как есть.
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
    // error_class — единственное поле отсюда, которое идёт в лейбл
    // Prometheus, поэтому его обязательно стабилизируем. Берём
    // только FQCN (часть до `$`, чтобы анонимки-синтетические классы
    // не плодили варианты), потом ограничиваем 80 символами.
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

    // У события «сообщить об ошибке» в stackTrace лежит диагностика,
    // которую пользователь приложил осознанно, — храним её так же, как
    // стектрейс у обычной ошибки. Текст самого обращения приходит в
    // errorMessage и становится строкой лога в Loki.
    return cleanedCopy(raw, hasStack = name == BUG_REPORT_EVENT)
}

/**
 * Возвращает «причёсанную» копию события: длинные строки обрезаны,
 * в `extra` остаются только разрешённые ключи. Всё, что не из схемы,
 * молча выбрасывается — явный белый список безопаснее, чем перечислять
 * запреты.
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
            // Дополнительно ограничиваем общий размер `extra` в байтах —
            // на всякий случай, чтобы один большой JSON в поле не
            // прилетел в Loki целиком.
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
