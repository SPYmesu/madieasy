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
import io.ktor.http.HttpStatusCode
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
import su.spyme.madieasy.server.bot.TelegramBot.SendResult
import su.spyme.madieasy.server.service.redactSecrets
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.UnknownHostException
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** Обёртка над Bot API мессенджера MAX: только нужные методы. Обработка событий – в [maxRoutes]. */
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
    @Volatile var username: String? = null
        private set

    /** Подписывает вебхук в фоне; MAX недоступен – повторяет час, как у Telegram. */
    fun start(webhookUrl: String, scope: CoroutineScope) = scope.launch {
        repeat(60) {
            val ok = subscribe(webhookUrl) && resolveUsername() != null
            log.info("Регистрация webhook MAX: ${if (ok) "ok" else "FAILED"} → $webhookUrl")
            if (ok) return@launch
            delay(1.minutes)
        }
    }

    private suspend fun resolveUsername(): String? {
        username?.let { return it }
        username = (call(HttpMethod.Get, "me").result?.get("username") as? JsonPrimitive)?.contentOrNull
        return username
    }

    suspend fun subscribe(url: String): Boolean {
        return call(HttpMethod.Post, "subscriptions", body = buildJsonObject {
            put("url", JsonPrimitive(url))
            put("secret", JsonPrimitive(webhookSecret))
            put("update_types", buildJsonArray { MAX_UPDATE_TYPES.forEach { add(JsonPrimitive(it)) } })
        }).outcome == SendResult.OK
    }

    suspend fun send(chatId: Long, message: MaxMessage): Boolean {
        val rows = message.choices.chunked(2).map { row ->
            // Нажатие отправляет текст кнопки от имени пользователя.
            row.map { buildJsonObject { put("type", JsonPrimitive("message")); put("text", JsonPrimitive(it)) } }
        } + listOfNotNull(openApp("Открыть расписание", message.startParam)?.let(::listOf))
        return post(mapOf("chat_id" to chatId), message.html, rows).outcome == SendResult.OK
    }

    /** Кнопка мини-приложения; `null` – имя бота ещё неизвестно. */
    suspend fun openApp(text: String, startParam: String?): JsonObject? = resolveUsername()?.let { bot ->
        buildJsonObject {
            put("type", JsonPrimitive("open_app"))
            put("text", JsonPrimitive(text))
            put("web_app", JsonPrimitive(bot))
            startParam?.let { put("payload", JsonPrimitive(it)) }
        }
    }

    /** Отправка: [to] – `chat_id` или `user_id`, [rows] – ряды кнопок. */
    suspend fun post(to: Map<String, Any>, html: String, rows: List<List<JsonObject>>): CallResult =
        call(HttpMethod.Post, "messages", to, message(html, rows))

    fun message(html: String, rows: List<List<JsonObject>>): JsonObject = buildJsonObject {
        put("text", JsonPrimitive(html))
        put("format", JsonPrimitive("html"))
        if (rows.isNotEmpty()) put("attachments", buildJsonArray {
            add(buildJsonObject {
                put("type", JsonPrimitive("inline_keyboard"))
                put("payload", buildJsonObject {
                    put("buttons", buildJsonArray { rows.forEach { row -> add(buildJsonArray { row.forEach(::add) }) } })
                })
            })
        })
    }

    /** [result] `null` – метод не выполнен, почему – в [outcome], как у [TelegramBot.call]. */
    class CallResult(val outcome: SendResult, val result: JsonObject?)

    /** Любой метод API. На «слишком часто» (не больше двух сообщений в секунду на беседу) повторяет один раз. */
    suspend fun call(method: HttpMethod, path: String, params: Map<String, Any> = emptyMap(), body: JsonObject? = null): CallResult {
        val (first, status) = request(method, path, params, body)
        if (status != HttpStatusCode.TooManyRequests) return first
        delay(1.seconds)
        return request(method, path, params, body).first
    }

    private suspend fun request(method: HttpMethod, path: String, params: Map<String, Any>, body: JsonObject?): Pair<CallResult, HttpStatusCode?> {
        var outcome = "ok"
        try {
            val response = client.request("$apiUrl/$path") {
                this.method = method
                header(HttpHeaders.Authorization, token)
                params.forEach { (name, value) -> parameter(name, value) }
                if (body != null) {
                    contentType(ContentType.Application.Json)
                    setBody(body.toString())
                }
            }
            val text = response.bodyAsText()
            val status = response.status
            if (status.isSuccess()) {
                val result = json.parseToJsonElement(text).jsonObject
                if ((result["success"] as? JsonPrimitive)?.booleanOrNull != false) return CallResult(SendResult.OK, result) to status
            }
            outcome = "api_error"
            // Отвечает не MAX, а шлюз перед ним: его код – не отказ получателя.
            val fromMax = runCatching { json.parseToJsonElement(text) is JsonObject }.getOrDefault(false)
            log.warn("MAX API $path: HTTP ${status.value} ${text.take(300)}")
            return CallResult(when {
                status.isSuccess() -> SendResult.REJECTED
                // Ответа ждал шлюз, а не мы: сообщение могло и дойти.
                status == HttpStatusCode.GatewayTimeout -> SendResult.UNCLEAR
                !fromMax || status in RETRYABLE -> SendResult.FAILED
                status == HttpStatusCode.Forbidden -> SendResult.FORBIDDEN
                status.value in 400..499 -> SendResult.REJECTED
                else -> SendResult.FAILED
            }, null) to status
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            outcome = "exception"
            log.warn("MAX API $path упал с исключением: ${redactSecrets(e.message.orEmpty())}")
            // Соединения не было – запрос точно не ушёл; иначе сообщение могло и дойти.
            val unsent = e is ConnectException || e is NoRouteToHostException || e is UnknownHostException
            return CallResult(if (unsent) SendResult.FAILED else SendResult.UNCLEAR, null) to null
        } finally {
            // Номера бесед из пути убраны: иначе у каждой была бы своя метрика.
            registry.counter("max_send_total", "method", path.replace(CHAT_ID, "id"), "outcome", outcome).increment()
        }
    }

    private companion object {
        val CHAT_ID = Regex("-?\\d+")
        // 401 – не принят токен самого бота, получатель ни при чём.
        val RETRYABLE = setOf(HttpStatusCode.Unauthorized, HttpStatusCode.RequestTimeout, HttpStatusCode.TooManyRequests)
    }
}

/**
 * Ответ бота MAX. [choices] – кнопки с готовым текстом запроса, [startParam] –
 * что откроет мини-приложение (`group-1234`), `null` – главный экран.
 */
data class MaxMessage(val html: String, val startParam: String? = null, val choices: List<String> = emptyList())
