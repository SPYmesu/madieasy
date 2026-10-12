package su.spyme.madieasy.server.ratings

import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.statement.bodyAsText
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.slf4j.LoggerFactory
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TimeSource

/** Строка рейтинга: равное число пользователей — одно место на всех. */
@Serializable
data class RatingEntry(val name: String, val users: Int, val place: Int)

/**
 * Ответ `/api/ratings`. [groups] и [platforms] — null, когда статистика
 * недоступна; донатеры от неё не зависят и есть всегда.
 */
@Serializable
data class Ratings(
    val days: Int,
    val groups: List<RatingEntry>?,
    val platforms: List<RatingEntry>?,
    val donors: List<String>,
)

/** Периоды, за которые считаются рейтинги. */
val RATING_DAYS = setOf(1, 7, 30)

private val CACHE_TTL = 10.minutes

// Те же события и фильтр синтетики, что на борде «Продукт» в Grafana.
private const val APP_STARTED = """{service="madieasy-bot", logger="AppEvents"} | json | name="app_started" | anonymousId !~ "(smoke.*|bot|e2e.*)""""

// Платформа — по префиксу anonymousId: в поле app у webapp одно значение на
// Telegram, VK и браузер.
private const val PLATFORM = """label_format plat=`{{ if hasPrefix "tg-" .anonymousId }}telegram{{ else if hasPrefix "vk-" .anonymousId }}vk{{ else if hasPrefix "web-" .anonymousId }}web{{ else }}{{ .app }}{{ end }}`"""

internal fun groupsQuery(days: Int) =
    """count by (groupName) (count by (groupName, anonymousId) (count_over_time($APP_STARTED | groupName != "" [${days}d])))"""

internal fun platformsQuery(days: Int) =
    """count by (plat) (count by (plat, anonymousId) (count_over_time($APP_STARTED | $PLATFORM [${days}d])))"""

private val json = Json { ignoreUnknownKeys = true }

/** Число по значению метки [label] из instant-ответа Loki. */
internal fun parseLokiVector(body: String, label: String): Map<String, Int> {
    val root = json.parseToJsonElement(body).jsonObject
    require(root["status"]?.jsonPrimitive?.content == "success") { "Loki: ${body.take(200)}" }
    return root.getValue("data").jsonObject.getValue("result").jsonArray.mapNotNull { item ->
        val o = item.jsonObject
        val name = o.getValue("metric").jsonObject[label]?.jsonPrimitive?.content ?: return@mapNotNull null
        name to o.getValue("value").jsonArray[1].jsonPrimitive.content.toInt()
    }.toMap()
}

/** По убыванию, при равенстве — по имени; место = 1 + сколько строк строго выше. */
internal fun rank(counts: Map<String, Int>): List<RatingEntry> =
    // O(n²), групп сотни; сортированный проход, если их станут тысячи.
    counts.entries
        .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
        .map { e -> RatingEntry(e.key, e.value, counts.values.count { it > e.value } + 1) }

/** Одно имя на строку, по порядку; пустые строки и `#` — комментарии. */
internal fun readDonors(file: File): List<String> =
    if (!file.isFile) emptyList()
    else file.readLines().map(String::trim).filter { it.isNotEmpty() && !it.startsWith("#") }

/**
 * Рейтинги групп и платформ: сколько разных людей запускали приложение за
 * период. Loki есть только на основном сервере — там считаем сами ([lokiUrl]); копии
 * берут готовые цифры у основного сервера ([upstreamUrl]). Донатеров каждый экземпляр
 * читает из своего [donorsFile].
 */
class RatingsService(
    private val client: HttpClient,
    private val lokiUrl: String?,
    private val upstreamUrl: String?,
    private val donorsFile: File,
) {
    private val log = LoggerFactory.getLogger(RatingsService::class.java)

    private class Stats(val groups: List<RatingEntry>, val platforms: List<RatingEntry>) {
        val at = TimeSource.Monotonic.markNow()
    }

    private val cache = ConcurrentHashMap<Int, Stats>()

    suspend fun ratings(days: Int): Ratings {
        val stats = stats(days)
        return Ratings(days, stats?.groups, stats?.platforms, readDonors(donorsFile))
    }

    private suspend fun stats(days: Int): Stats? {
        val cached = cache[days]
        if (cached != null && cached.at.elapsedNow() < CACHE_TTL) return cached
        val fresh = runCatching { fetch(days) }
            .onFailure { log.warn("Рейтинги за $days дн. не получены: ${it.message}") }
            .getOrNull()
        if (fresh != null) cache[days] = fresh
        // Старые цифры лучше пустого экрана, пока Loki или сервер недоступны.
        return fresh ?: cached
    }

    private suspend fun fetch(days: Int): Stats? = when {
        lokiUrl != null -> Stats(
            groups = rank(loki(groupsQuery(days), "groupName")),
            platforms = rank(loki(platformsQuery(days), "plat")),
        )
        upstreamUrl != null -> {
            val body = client.get("$upstreamUrl/api/ratings") { parameter("days", days) }.bodyAsText()
            val r = json.decodeFromString<Ratings>(body)
            if (r.groups != null && r.platforms != null) Stats(r.groups, r.platforms) else null
        }
        else -> null
    }

    private suspend fun loki(query: String, label: String): Map<String, Int> =
        parseLokiVector(client.get("$lokiUrl/loki/api/v1/query") { parameter("query", query) }.bodyAsText(), label)
}
