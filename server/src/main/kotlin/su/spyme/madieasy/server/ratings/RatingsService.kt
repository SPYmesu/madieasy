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

/**
 * Строка рейтинга. Равное число пользователей — одно место, следующее идёт
 * без пропуска (5, 5, 6). [devices] — сколько из них с ПК, Android и iOS;
 * есть только у групп.
 */
@Serializable
data class RatingEntry(
    val name: String,
    val users: Int,
    val place: Int,
    val devices: Map<String, Int>? = null,
)

/**
 * Ответ `/api/ratings`. [groups], [devices] и [sources] — null, когда
 * статистика недоступна; донатеры от неё не зависят и есть всегда.
 */
@Serializable
data class Ratings(
    val days: Int,
    val groups: List<RatingEntry>? = null,
    val devices: List<RatingEntry>? = null,
    val sources: List<RatingEntry>? = null,
    val donors: List<String> = emptyList(),
)

/** Периоды, за которые считаются рейтинги. */
val RATING_DAYS = setOf(1, 7, 30)

private val CACHE_TTL = 10.minutes

// Те же события и фильтр синтетики, что на борде «Продукт» в Grafana.
private const val APP_STARTED = """{service="madieasy-bot", logger="AppEvents"} | json | name="app_started" | anonymousId !~ "(smoke.*|bot|e2e.*)""""

// Источник — по префиксу anonymousId: в поле app у webapp одно значение на
// Telegram, VK и браузер.
private const val SOURCE = """label_format src=`{{ if hasPrefix "tg-" .anonymousId }}telegram{{ else if hasPrefix "vk-" .anonymousId }}vk{{ else if hasPrefix "web-" .anonymousId }}web{{ else }}app{{ end }}`"""

// Устройство — по полю platform: у мобилки это версия ОС, у webapp начало
// user-agent. Safari на iPad представляется Mac'ом и попадает в ПК.
private const val DEVICE = """label_format dev=`{{ if or (contains "iPhone" .platform) (contains "iPad" .platform) (eq .app "ios") }}ios{{ else if contains "Android" .platform }}android{{ else }}pc{{ end }}`"""

private fun uniqueBy(labels: String, stages: String, days: Int) =
    """count by ($labels) (count by ($labels, anonymousId) (count_over_time($APP_STARTED$stages [${days}d])))"""

internal fun groupsQuery(days: Int) = uniqueBy("groupName", """ | groupName != """"", days)
internal fun groupDevicesQuery(days: Int) = uniqueBy("groupName, dev", """ | groupName != "" | $DEVICE""", days)
internal fun devicesQuery(days: Int) = uniqueBy("dev", " | $DEVICE", days)
internal fun sourcesQuery(days: Int) = uniqueBy("src", " | $SOURCE", days)

private val json = Json { ignoreUnknownKeys = true }

/** Строки instant-ответа Loki: метки серии и число. */
internal fun parseLokiVector(body: String): List<Pair<Map<String, String>, Int>> {
    val root = json.parseToJsonElement(body).jsonObject
    require(root["status"]?.jsonPrimitive?.content == "success") { "Loki: ${body.take(200)}" }
    return root.getValue("data").jsonObject.getValue("result").jsonArray.map { item ->
        val o = item.jsonObject
        val labels = o.getValue("metric").jsonObject.mapValues { it.value.jsonPrimitive.content }
        labels to o.getValue("value").jsonArray[1].jsonPrimitive.content.toInt()
    }
}

/** Число по значению метки [label]; серии без неё пропускаются. */
internal fun byLabel(rows: List<Pair<Map<String, String>, Int>>, label: String): Map<String, Int> =
    rows.mapNotNull { (labels, n) -> labels[label]?.let { it to n } }.toMap()

/** По убыванию, при равенстве — по имени; место — номер числа среди разных чисел. */
internal fun rank(counts: Map<String, Int>, devices: Map<String, Map<String, Int>> = emptyMap()): List<RatingEntry> {
    val levels = counts.values.distinct().sortedDescending()
    return counts.entries
        .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
        .map { e -> RatingEntry(e.key, e.value, levels.indexOf(e.value) + 1, devices[e.key]) }
}

/** Одно имя на строку, по порядку; пустые строки и `#` — комментарии. */
internal fun readDonors(file: File): List<String> =
    if (!file.isFile) emptyList()
    else file.readLines().map(String::trim).filter { it.isNotEmpty() && !it.startsWith("#") }

/**
 * Рейтинги групп, устройств и источников: сколько разных людей запускали
 * приложение за период. Loki есть только на основном сервере — там считаем сами
 * ([lokiUrl]); копии берут готовые цифры у основного сервера ([upstreamUrl]). Донатеров
 * каждый экземпляр читает из своего [donorsFile].
 */
class RatingsService(
    private val client: HttpClient,
    private val lokiUrl: String?,
    private val upstreamUrl: String?,
    private val donorsFile: File,
) {
    private val log = LoggerFactory.getLogger(RatingsService::class.java)

    private class Stats(val groups: List<RatingEntry>, val devices: List<RatingEntry>, val sources: List<RatingEntry>) {
        val at = TimeSource.Monotonic.markNow()
    }

    private val cache = ConcurrentHashMap<Int, Stats>()

    suspend fun ratings(days: Int): Ratings {
        val stats = stats(days)
        return Ratings(days, stats?.groups, stats?.devices, stats?.sources, readDonors(donorsFile))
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
        lokiUrl != null -> {
            // Общее число людей группы — отдельным запросом: один аккаунт
            // Telegram бывает и на телефоне, и на ПК, сумма по устройствам больше.
            val devices = loki(groupDevicesQuery(days))
                .groupBy({ it.first["groupName"].orEmpty() }, { it.first["dev"].orEmpty() to it.second })
                .mapValues { it.value.toMap() }
            Stats(
                groups = rank(byLabel(loki(groupsQuery(days)), "groupName"), devices),
                devices = rank(byLabel(loki(devicesQuery(days)), "dev")),
                sources = rank(byLabel(loki(sourcesQuery(days)), "src")),
            )
        }
        upstreamUrl != null -> {
            val body = client.get("$upstreamUrl/api/ratings") { parameter("days", days) }.bodyAsText()
            val r = json.decodeFromString<Ratings>(body)
            if (r.groups != null && r.devices != null && r.sources != null) Stats(r.groups, r.devices, r.sources) else null
        }
        else -> null
    }

    private suspend fun loki(query: String) =
        parseLokiVector(client.get("$lokiUrl/loki/api/v1/query") { parameter("query", query) }.bodyAsText())
}
