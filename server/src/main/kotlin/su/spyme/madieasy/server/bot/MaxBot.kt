package su.spyme.madieasy.server.bot

import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import io.micrometer.core.instrument.MeterRegistry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import org.slf4j.LoggerFactory
import kotlin.time.Duration.Companion.minutes

/** Обёртка над Bot API мессенджера MAX: только нужные методы. Обработка событий — в [maxRoutes]. */
class MaxBot(
    private val client: HttpClient,
    private val token: String,
    private val apiUrl: String,
    private val registry: MeterRegistry,
) {
    private val log = LoggerFactory.getLogger("MaxBot")
    private val json = Json { ignoreUnknownKeys = true }

    /** MAX повторяет его в заголовке `X-Max-Bot-Api-Secret` каждого события. */
    val webhookSecret: String = webhookSecretOf(token)

    /** Ник бота: по нему кнопка `open_app` находит мини-приложение. */
    @Volatile private var username: String? = null

    /** Подписывает вебхук в фоне; MAX недоступен — повторяет час, как у Telegram. */
    fun start(webhookUrl: String, scope: CoroutineScope) = scope.launch {
        repeat(60) {
            val ok = resolveUsername() != null && subscribe(webhookUrl)
            log.info("Регистрация webhook MAX: ${if (ok) "ok" else "FAILED"} → $webhookUrl")
            if (ok) return@launch
            delay(1.minutes)
        }
    }

    private suspend fun resolveUsername(): String? {
        username?.let { return it }
        username = (call(HttpMethod.Get, "me")?.get("username") as? JsonPrimitive)?.contentOrNull
        return username
    }

    suspend fun subscribe(url: String): Boolean {
        val response = call(HttpMethod.Post, "subscriptions", buildJsonObject {
            put("url", JsonPrimitive(url))
            put("secret", JsonPrimitive(webhookSecret))
            put("update_types", buildJsonArray { MAX_UPDATE_TYPES.forEach { add(JsonPrimitive(it)) } })
        })
        return (response?.get("success") as? JsonPrimitive)?.booleanOrNull == true
    }

    suspend fun send(chatId: Long, message: MaxMessage): Boolean {
        val rows = message.choices.chunked(2).map { row ->
            // Нажатие отправляет текст кнопки от имени пользователя.
            row.map { buildJsonObject { put("type", JsonPrimitive("message")); put("text", JsonPrimitive(it)) } }
        } + listOfNotNull(resolveUsername()?.let { bot ->
            listOf(buildJsonObject {
                put("type", JsonPrimitive("open_app"))
                put("text", JsonPrimitive("Открыть расписание"))
                put("web_app", JsonPrimitive(bot))
                message.startParam?.let { put("payload", JsonPrimitive(it)) }
            })
        })
        return call(HttpMethod.Post, "messages", buildJsonObject {
            put("text", JsonPrimitive(message.html))
            put("format", JsonPrimitive("html"))
            if (rows.isNotEmpty()) put("attachments", buildJsonArray {
                add(buildJsonObject {
                    put("type", JsonPrimitive("inline_keyboard"))
                    put("payload", buildJsonObject {
                        put("buttons", buildJsonArray { rows.forEach { row -> add(buildJsonArray { row.forEach(::add) }) } })
                    })
                })
            })
        }, chatId) != null
    }

    private suspend fun call(method: HttpMethod, path: String, body: JsonObject? = null, chatId: Long? = null): JsonObject? {
        var outcome = "ok"
        try {
            val response = client.request("$apiUrl/$path") {
                this.method = method
                header(HttpHeaders.Authorization, token)
                chatId?.let { parameter("chat_id", it) }
                if (body != null) {
                    contentType(ContentType.Application.Json)
                    setBody(body.toString())
                }
            }
            val text = response.bodyAsText()
            if (response.status.isSuccess()) return json.parseToJsonElement(text).jsonObject
            outcome = "api_error"
            log.warn("MAX API $path: HTTP ${response.status.value} ${text.take(300)}")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            outcome = "exception"
            log.warn("MAX API $path упал с исключением: ${e.message}")
        } finally {
            registry.counter("max_send_total", "method", path, "outcome", outcome).increment()
        }
        return null
    }
}

/**
 * Ответ бота MAX. [choices] — кнопки с готовым текстом запроса, [startParam] —
 * что откроет мини-приложение (`group-1234`), `null` — главный экран.
 */
data class MaxMessage(val html: String, val startParam: String? = null, val choices: List<String> = emptyList())
