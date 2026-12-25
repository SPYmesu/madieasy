package su.spyme.madieasy.server.api

import io.ktor.http.HttpStatusCode
import io.ktor.server.plugins.ratelimit.RateLimitName
import io.ktor.server.plugins.ratelimit.rateLimit
import io.ktor.server.request.receiveText
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.post
import io.micrometer.core.instrument.MeterRegistry
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import net.logstash.logback.marker.Markers
import org.slf4j.LoggerFactory
import su.spyme.madieasy.server.assistant.scrub
import su.spyme.madieasy.server.plugins.clientAddress
import su.spyme.madieasy.server.service.MadiService

private val log = LoggerFactory.getLogger("AppEvents")
private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }

private const val MAX_PAYLOAD_BYTES = 64 * 1024
private const val MAX_BATCH_SIZE = 50
private const val MAX_STACK_BYTES = 4 * 1024
private const val MAX_MSG_BYTES = 1024
private const val MAX_EXTRA_BYTES = 1024
private const val MAX_IDS_PER_ADDRESS = 30

// Сюда попадает то, что человек набрал сам.
private val FREE_TEXT = setOf("navQuery", "navFrom", "navTo")
private const val MAX_FREE_TEXT = 64

/** Длиннее – не запрос, а вставленный текст: не пишем вовсе, обрезок почты или ссылки уже не узнать. */
internal const val MAX_TYPED = 300

// Разрешённые ключи в поле `extra`. Всё, чего нет в этом множестве,
// тихо отбрасывается. Список держим коротким — произвольный
// пользовательский ввод НЕ должен попадать в лейблы Prometheus или
// поля лога Loki. Исключение – [FREE_TEXT], личное из него вырезается.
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
    // Indoor-навигация: id точек, пара корпусов маршрута и выбранный
    // вариант смены этажа (stairs / elevator).
    "navFrom", "navTo", "navBuildings", "navAccessible", "navVertical",
    // Поиск навигатора: введённый текст и позиция выбранной подсказки
    // (0 – Enter без выбора). Текст нужен, чтобы видеть, что ищут и не находят.
    "navQuery", "navRank",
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
fun Route.eventsRoutes(
    registry: MeterRegistry,
    service: MadiService,
    zaochGroups: () -> Set<String> = { emptySet() },
) {
    val labels = EventLabels()
    val ids = IdsPerAddress(MAX_IDS_PER_ADDRESS)
    rateLimit(RateLimitName("app-events")) {
        post("/api/_events") {
            val address = call.clientAddress()
            val text = call.receiveText()
            if (text.length > MAX_PAYLOAD_BYTES) {
                registry.counter("app_events_dropped_total", "reason", "too_big").increment()
                call.respond(HttpStatusCode.PayloadTooLarge)
                return@post
            }

            val array: JsonArray = try {
                json.parseToJsonElement(text) as? JsonArray ?: run {
                    registry.counter("app_events_dropped_total", "reason", "invalid").increment()
                    call.respond(HttpStatusCode.BadRequest, "expected JSON array")
                    return@post
                }
            } catch (_: Exception) {
                registry.counter("app_events_dropped_total", "reason", "invalid").increment()
                call.respond(HttpStatusCode.BadRequest, "malformed JSON")
                return@post
            }

            if (array.size > MAX_BATCH_SIZE) {
                registry.counter("app_events_dropped_total", "reason", "too_big").increment()
                call.respond(HttpStatusCode.PayloadTooLarge, "max $MAX_BATCH_SIZE events per batch")
                return@post
            }

            registry.summary("app_events_batch_size").record(array.size.toDouble())

            // Справочник групп берём один раз на батч (12-часовой кэш
            // MadiService и разобранная статика заочки): по нему сверяется
            // имя группы.
            val groups = KnownGroups(
                runCatching { service.getGroups().associate { it.id to it.name } }.getOrNull(),
                runCatching(zaochGroups).getOrDefault(emptySet()),
            )

            var accepted = 0
            for (raw in array) {
                val obj = raw as? JsonObject ?: continue
                val resolved = verifyGroup(obj, groups)
                var processed = processEvent(resolved, registry, labels) ?: continue
                val id = processed["anonymousId"]?.jsonPrimitive?.contentOrNull
                if (id != null && !ids.allow(address, id)) {
                    registry.counter("app_events_ids_capped_total").increment()
                    processed = JsonObject(processed + ("anonymousId" to JsonPrimitive(IdsPerAddress.OVERFLOW)))
                }
                accepted++
                logEvent(processed)
            }
            call.respond(mapOf("accepted" to accepted, "received" to array.size))
        }
    }
}

/**
 * Логирует событие с **плоскими** полями верхнего уровня: LogstashEncoder
 * раскладывает entries маркера по корню JSON-строки. В Loki `kind`, `app`,
 * `name`, `errorClass`, `groupId` и прочее лежат сразу на верхнем уровне —
 * в LogQL фильтруем через `| json | groupId="..."`, не возясь с
 * `extra.groupId`. С кардинальностью всё в порядке: значения этих полей
 * уже ограничены выше в валидаторе /api/_events.
 */
private fun logEvent(payload: JsonObject) {
    val fields = mutableMapOf<String, String>()
    // stackTrace тоже кладём в поля маркера: logback пишет в лог только
    // их и сообщение, поэтому без этого ни стектрейс падения, ни снимок
    // состояния из формы «Сообщить об ошибке» до Loki не доезжают.
    // Размер уже ограничен выше (4 КБ).
    listOf("kind", "app", "appVersion", "platform", "screen", "name", "errorClass", "anonymousId", "stackTrace")
        .forEach { key -> payload[key]?.jsonPrimitive?.contentOrNull?.let { fields[key] = it } }
    (payload["extra"] as? JsonObject)?.forEach { (k, v) ->
        (v as? JsonPrimitive)?.contentOrNull?.let { fields[k] = it }
    }
    val msg = payload["errorMessage"]?.jsonPrimitive?.contentOrNull
        ?: payload["name"]?.jsonPrimitive?.contentOrNull
        ?: "app_event"
    log.info(Markers.appendEntries(fields), msg)
}

/** Очные группы id → имя (null, если МАДИ недоступен и кэша нет) и имена заочных. */
private class KnownGroups(val fullTime: Map<Int, String>?, val zaoch: Set<String>) {
    private val fullTimeNames = fullTime?.values?.toSet().orEmpty()
    fun isKnownName(name: String) = name in fullTimeNames || name in zaoch
}

/**
 * Имя группы приходит от клиента, а по нему строится публичный рейтинг
 * групп: его правили в localStorage и накручивали выдуманные группы.
 * Поэтому имя пишем только сверенное со справочником. При `groupId` оно
 * всегда берётся из справочника (заодно лечит плейсхолдер `#NNNN` из
 * deep-link `?startapp=group-NNNN`), без id проходит только существующее.
 * Неизвестные id и имена выбрасываются, как и всё при пустом справочнике.
 */
private fun verifyGroup(raw: JsonObject, groups: KnownGroups): JsonObject {
    val extra = raw["extra"] as? JsonObject ?: return raw
    if ("groupId" !in extra && "groupName" !in extra) return raw
    val gid = (extra["groupId"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull()
    val gname = (extra["groupName"] as? JsonPrimitive)?.contentOrNull
    val newExtra = extra.toMutableMap()
    val real = gid?.let { groups.fullTime?.get(it) }
    when {
        real != null -> newExtra["groupName"] = JsonPrimitive(real)
        gid == null && gname != null && groups.isKnownName(gname) -> {}
        else -> { newExtra.remove("groupId"); newExtra.remove("groupName") }
    }
    return JsonObject(raw + ("extra" to JsonObject(newExtra)))
}

/**
 * Сколько различных значений одного лейбла метрики допускаем. Значения
 * приходят от клиентов, и без предела каждое новое создавало бы серию в
 * Prometheus. Вошедшие первыми остаются как есть, остальные сливаются в
 * [OVERFLOW]; сам счёт событий при этом не теряется.
 */
internal class LabelLimiter(private val max: Int) {
    private val seen = HashSet<String>()

    @Synchronized
    fun bound(value: String): String =
        if (value in seen || (seen.size < max && seen.add(value))) value else OVERFLOW

    companion object {
        const val OVERFLOW = "other"
    }
}

/**
 * Рейтинги считают разных людей по anonymousId, а его выбирает клиент: пачкой
 * выдуманных id группу поднимали в «Топ», а их тысячами можно упереть запрос
 * рейтинга в предел серий Loki. Поэтому с одного адреса за сутки проходят не
 * больше [max] разных id, остальные сливаются в один [OVERFLOW] — в рейтинге
 * это один человек. Само событие не теряется.
 */
// в памяти, сброс в полночь UTC и на рестарте; общий адрес кампуса больше max в сутки сольётся.
internal class IdsPerAddress(private val max: Int, private val now: () -> Long = System::currentTimeMillis) {
    private var day = -1L
    private val seen = HashMap<String, MutableSet<String>>()

    @Synchronized
    fun allow(address: String, id: String): Boolean {
        val today = now() / 86_400_000
        if (today != day) { day = today; seen.clear() }
        val known = seen.getOrPut(address) { HashSet() }
        return id in known || (known.size < max && known.add(id))
    }

    companion object {
        const val OVERFLOW = "overflow"
    }
}

/** Ограничители лейблов метрик событий; живут столько же, сколько маршрут. */
private class EventLabels {
    val name = LabelLimiter(150)
    val errorClass = LabelLimiter(50)
    val screen = LabelLimiter(50)
    val appVersion = LabelLimiter(30)
}

private fun processEvent(raw: JsonObject, registry: MeterRegistry, labels: EventLabels): JsonObject? {
    val kind = raw["kind"]?.jsonPrimitive?.contentOrNull ?: return null
    val app = raw["app"]?.jsonPrimitive?.contentOrNull
        ?.takeIf { it in APP_VALUES }
        ?: "unknown"
    val appVersion = labels.appVersion.bound(
        raw["appVersion"]?.jsonPrimitive?.contentOrNull?.take(32) ?: "unknown",
    )
    val screen = labels.screen.bound(
        raw["screen"]?.jsonPrimitive?.contentOrNull?.take(40) ?: "unknown",
    )

    val (counter, labelKey, label) = when (kind) {
        // error_class — единственное поле отсюда, которое идёт в лейбл
        // Prometheus, поэтому его обязательно стабилизируем. Берём
        // только FQCN (часть до `$`, чтобы анонимки-синтетические классы
        // не плодили варианты), потом ограничиваем 80 символами.
        "error" -> Triple(
            "app_errors_total",
            "error_class",
            labels.errorClass.bound(
                raw["errorClass"]?.jsonPrimitive?.contentOrNull?.substringBefore('$')?.take(80) ?: "unknown",
            ),
        )
        "event" -> Triple(
            "app_events_total",
            "name",
            labels.name.bound(raw["name"]?.jsonPrimitive?.contentOrNull?.take(60) ?: "unknown"),
        )
        else -> {
            registry.counter("app_events_dropped_total", "reason", "invalid").increment()
            return null
        }
    }
    registry.counter(
        counter,
        "app", app,
        labelKey, label,
        "screen", screen,
        "app_version", appVersion,
    ).increment()

    // У события «сообщить об ошибке» в stackTrace лежит диагностика,
    // которую пользователь приложил осознанно, — храним её так же, как
    // стектрейс у обычной ошибки. Текст самого обращения приходит в
    // errorMessage и становится строкой лога в Loki. Имя берём из самого
    // события: в лейбле оно могло слиться в «other».
    val isBugReport = raw["name"]?.jsonPrimitive?.contentOrNull == BUG_REPORT_EVENT
    return cleanedCopy(raw, app, hasStack = kind == "error" || isBugReport)
}

/**
 * Возвращает «причёсанную» копию события: длинные строки обрезаны,
 * в `extra` остаются только разрешённые ключи. Всё, что не из схемы,
 * молча выбрасывается — явный белый список безопаснее, чем перечислять
 * запреты.
 */
private fun cleanedCopy(raw: JsonObject, app: String, hasStack: Boolean): JsonObject {
    val out = mutableMapOf<String, kotlinx.serialization.json.JsonElement>()
    raw["kind"]?.let { out["kind"] = it }
    // Тот же проверенный по белому списку app, что и в метрике, а не сырое значение клиента.
    out["app"] = JsonPrimitive(app)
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
        val filtered = obj.filterKeys { it in EXTRA_WHITELIST }.mapValues { (key, value) ->
            if (key in FREE_TEXT) JsonPrimitive(typedText((value as? JsonPrimitive)?.contentOrNull.orEmpty())) else value
        }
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

/** Набранное человеком в том виде, в каком его можно писать в лог. */
internal fun typedText(text: String): String =
    text.takeIf { it.length <= MAX_TYPED }?.let(::scrub).orEmpty().take(MAX_FREE_TEXT)

private fun clipString(element: kotlinx.serialization.json.JsonElement, max: Int): JsonPrimitive =
    JsonPrimitive(((element as? JsonPrimitive)?.contentOrNull ?: "").take(max))
