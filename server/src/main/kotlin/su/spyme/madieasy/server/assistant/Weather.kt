package su.spyme.madieasy.server.assistant

import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.isSuccess
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.datetime.Clock
import kotlinx.datetime.Instant
import kotlinx.datetime.LocalDate
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.math.roundToInt
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * Погода у МАДИ с Open-Meteo: бесплатно для некоммерческих проектов, данные CC BY 4.0 – ссылка на
 * источник обязательна ([SOURCE]). Запрос всегда один и тот же, про место университета: о том, кто
 * и что спросил, сервис не узнаёт. Ответ общий на всех, живёт полчаса.
 */
class Weather(private val client: HttpClient, private val now: () -> Instant = { Clock.System.now() }) {

    @Serializable
    private class Forecast(val current: Current, val daily: Daily)

    @Serializable
    private class Current(
        @SerialName("temperature_2m") val temperature: Double,
        @SerialName("apparent_temperature") val feels: Double,
        @SerialName("weather_code") val code: Int,
        @SerialName("wind_speed_10m") val wind: Double,
    )

    @Serializable
    private class Daily(
        val time: List<LocalDate>,
        @SerialName("weather_code") val code: List<Int?>,
        @SerialName("temperature_2m_min") val min: List<Double?>,
        @SerialName("temperature_2m_max") val max: List<Double?>,
        @SerialName("precipitation_probability_max") val rain: List<Int?>,
    )

    private val lock = Mutex()
    private var loaded: Pair<Instant, Forecast>? = null

    /** Когда можно спросить снова после сбоя: сервис бывает перегружен, долбить его незачем. */
    private var retryAt = Instant.DISTANT_PAST

    /** Погода словами на [date]; null – сервис не ответил или так далеко прогноза нет. */
    suspend fun describe(date: LocalDate, today: LocalDate): String? {
        val f = forecast() ?: return null
        val i = f.daily.time.indexOf(date).takeIf { it >= 0 } ?: return null
        val min = f.daily.min.getOrNull(i) ?: return null
        val max = f.daily.max.getOrNull(i) ?: return null
        val rain = f.daily.rain.getOrNull(i) ?: 0
        val cold = if (date == today) f.current.feels else min
        return listOfNotNull(
            if (date == today) "Сейчас ${degrees(f.current.temperature)}, ощущается как ${degrees(f.current.feels)}, ${sky(f.current.code)}, " +
                "ветер ${f.current.wind.roundToInt()} м/с." else null,
            "${if (date == today) "За день" else "Прогноз"}: от ${degrees(min)} до ${degrees(max)}, ${sky(f.daily.code.getOrNull(i) ?: 0)}" +
                (if (rain >= 20) ", осадки – $rain %" else "") + ".",
            "👕 " + clothes(cold, rain),
        ).joinToString("\n")
    }

    /** Одной строкой для прогноза на неделю. */
    suspend fun brief(date: LocalDate): String? {
        val daily = forecast()?.daily ?: return null
        val i = daily.time.indexOf(date).takeIf { it >= 0 } ?: return null
        val min = daily.min.getOrNull(i) ?: return null
        val max = daily.max.getOrNull(i) ?: return null
        return "от ${degrees(min)} до ${degrees(max)}, ${sky(daily.code.getOrNull(i) ?: 0)}"
    }

    private suspend fun forecast(): Forecast? = lock.withLock {
        loaded?.takeIf { now() - it.first < 30.minutes }?.let { return it.second }
        if (now() < retryAt) return null
        val fresh = withTimeoutOrNull(5.seconds) {
            runCatching {
                val response = client.get(URL)
                if (response.status.isSuccess()) json.decodeFromString<Forecast>(response.bodyAsText()) else null
            }.getOrNull()
        }
        if (fresh == null) retryAt = now() + 1.minutes else loaded = now() to fresh
        fresh
    }

    companion object {
        const val SOURCE = "<a href=\"https://open-meteo.com/\">Open-Meteo</a>"
        private val json = Json { ignoreUnknownKeys = true }
        private const val URL = "https://api.open-meteo.com/v1/forecast?latitude=55.80&longitude=37.53" +
            "&current=temperature_2m,apparent_temperature,weather_code,wind_speed_10m" +
            "&daily=weather_code,temperature_2m_max,temperature_2m_min,precipitation_probability_max" +
            "&timezone=Europe%2FMoscow&forecast_days=16&wind_speed_unit=ms"

        internal fun degrees(t: Double): String = t.roundToInt().let { if (it > 0) "+$it°" else if (it < 0) "−${-it}°" else "0°" }

        /** Коды погоды ВМО. */
        internal fun sky(code: Int): String = when (code) {
            0, 1 -> "ясно"
            2 -> "переменная облачность"
            3 -> "пасмурно"
            45, 48 -> "туман"
            in 51..57 -> "морось"
            in 61..67, in 80..82 -> "дождь"
            in 71..77, 85, 86 -> "снег"
            in 95..99 -> "гроза"
            else -> "облачно"
        }

        internal fun clothes(cold: Double, rain: Int): String = when {
            cold <= -15 -> "Очень холодно: пуховик, шапка, шарф и перчатки."
            cold <= -3 -> "Зимняя куртка, шапка и перчатки."
            cold <= 7 -> "Тёплая куртка, шапка не помешает."
            cold <= 14 -> "Куртка или пальто."
            cold <= 20 -> "Кофта или лёгкая куртка."
            else -> "Можно одеться легко."
        } + if (rain >= 50 && cold > 0) " Возьмите зонт." else ""
    }
}
