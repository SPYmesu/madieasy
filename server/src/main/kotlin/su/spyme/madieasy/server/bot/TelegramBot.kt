package su.spyme.madieasy.server.bot

import io.ktor.client.HttpClient
import io.ktor.client.request.forms.formData
import io.ktor.client.request.forms.submitFormWithBinaryData
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import io.micrometer.core.instrument.MeterRegistry
import io.micrometer.core.instrument.Timer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.coroutines.CancellationException
import org.slf4j.LoggerFactory
import su.spyme.madieasy.server.service.redactSecrets
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

private fun hmac(token: String, text: String): String = Mac.getInstance("HmacSHA256")
    .apply { init(SecretKeySpec(token.toByteArray(), "HmacSHA256")) }
    .doFinal(text.toByteArray())
    .joinToString("") { "%02x".format(it) }

/** Секрет вебхука из токена бота: HMAC-SHA256 в hex. */
internal fun webhookSecretOf(token: String): String = hmac(token, "webhook-secret")

/**
 * Минимальная обёртка над Telegram Bot API. Здесь только те методы,
 * которые нам реально нужны. Сама обработка вебхука и inline-режим —
 * в [botRoutes].
 */
class TelegramBot(
    private val client: HttpClient,
    private val token: String,
    val webappUrl: String,
    private val registry: MeterRegistry,
) {
    private val log = LoggerFactory.getLogger("TelegramBot")
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }

    /**
     * @username бота. Подтягиваем при первом обращении через метод getMe.
     * Нужен, чтобы строить deep-link'и вида `t.me/<username>?startapp=…`
     * в inline-результатах.
     */
    @Volatile private var cachedUsername: String? = null
    val username: String get() = cachedUsername ?: "bot"

    /** Зовём один раз при старте, чтобы `username` был готов для deep-link'ов. */
    suspend fun resolveUsername(): String? {
        val resp = postJson("getMe", buildJsonObject {})
        val result = resp?.get("result") as? JsonObject
        val name = (result?.get("username") as? JsonPrimitive)?.contentOrNull
        if (!name.isNullOrBlank()) cachedUsername = name
        return cachedUsername
    }

    private fun endpoint(method: String) = "https://api.telegram.org/bot$token/$method"

    /**
     * Секрет вебхука: Telegram повторяет его в заголовке
     * `X-Telegram-Bot-Api-Secret-Token` каждого обновления, и вебхук других
     * запросов не принимает. Выводится из токена бота (HMAC-SHA256, hex — это
     * допустимые для Telegram символы), поэтому отдельной настройки не требует,
     * а после каждого старта setWebhook регистрирует тот же секрет.
     */
    val webhookSecret: String = webhookSecretOf(token)

    /** Код человека для статистики: у одного всегда один, а узнать по нему человека без токена бота нельзя. */
    fun askerCode(userId: Long): String = hmac(token, "asker:$userId").take(12)

    suspend fun setWebhook(url: String): Boolean {
        val body = buildJsonObject {
            put("url", JsonPrimitive(url))
            put("secret_token", JsonPrimitive(webhookSecret))
            // Накопившееся за рестарт не сбрасываем: в нём нажатия идущих перекличек.
            put("drop_pending_updates", JsonPrimitive(false))
            // chosen_inline_result в дефолтный allow-list Telegram НЕ входит,
            // поэтому подписываемся явно. Без этого продуктовая панель
            // «inline-режим» никогда не увидит сигнал «пользователь
            // выбрал группу X» — только поток inline_query, который шлётся
            // на каждое нажатие клавиши.
            put("allowed_updates", buildJsonArray {
                add(JsonPrimitive("message"))
                add(JsonPrimitive("inline_query"))
                add(JsonPrimitive("chosen_inline_result"))
                add(JsonPrimitive("callback_query"))
                add(JsonPrimitive("my_chat_member"))
                // Смена админов беседы; без явной подписки Telegram её не присылает.
                add(JsonPrimitive("chat_member"))
            })
        }
        return postJson("setWebhook", body)?.let { resp ->
            (resp["ok"] as? JsonPrimitive)?.booleanOrNull == true
        } ?: false
    }

    /** Адрес зарегистрированного вебхука: пусто – не зарегистрирован, `null` – Telegram не ответил. */
    suspend fun webhookUrl(): String? {
        val info = postJson("getWebhookInfo", buildJsonObject {})?.get("result") as? JsonObject ?: return null
        return (info["url"] as? JsonPrimitive)?.contentOrNull.orEmpty()
    }

    suspend fun sendMessage(chatId: Long, text: String, replyMarkup: JsonElement? = null): Boolean =
        send(chatId, text, replyMarkup) == SendResult.OK

    /** Как [sendMessage], но отличает «пользователь заблокировал бота» (403) от прочих сбоев. */
    suspend fun send(chatId: Long, text: String, replyMarkup: JsonElement? = null): SendResult =
        call("sendMessage", buildJsonObject {
            put("chat_id", JsonPrimitive(chatId))
            put("text", JsonPrimitive(text))
            put("parse_mode", JsonPrimitive("HTML"))
            if (replyMarkup != null) put("reply_markup", replyMarkup)
        }).outcome

    /** Ответ на [call]: поле `result` Telegram, `null` – метод не выполнен, почему – в [outcome]. */
    class CallResult(val outcome: SendResult, val result: JsonElement?) {
        /** id отправленного сообщения. */
        val messageId: Long? get() = ((result as? JsonObject)?.get("message_id") as? JsonPrimitive)?.contentOrNull?.toLongOrNull()
    }

    /** Любой метод Bot API с разбором отказа. */
    suspend fun call(method: String, body: JsonObject): CallResult {
        // Ответа с кодом не было: сообщение могло и дойти.
        var result = SendResult.UNCLEAR
        val ok = postJson(method, body) { code ->
            result = when {
                code == 403 -> SendResult.FORBIDDEN
                // 401 и 404 – не принят токен самого бота, получатель ни при чём.
                code != null && code in 400..499 && code !in setOf(401, 404, 429) -> SendResult.REJECTED
                else -> SendResult.FAILED
            }
        }
        return CallResult(if (ok != null) SendResult.OK else result, ok?.get("result"))
    }

    /**
     * [SendResult.FAILED] – не доставлено, но повтор может помочь; [SendResult.REJECTED] – отказ
     * навсегда (нет чата, плохой запрос); [SendResult.UNCLEAR] – ответ потерялся (таймаут, обрыв).
     */
    enum class SendResult { OK, FORBIDDEN, FAILED, REJECTED, UNCLEAR }

    /**
     * [personal] – ответ зависит от того, кто спросил: иначе Telegram отдаст его из кэша всем, кто
     * наберёт то же самое. [button] – кнопка над результатами: текст и параметр `/start` в личке бота.
     */
    suspend fun answerInlineQuery(
        queryId: String,
        results: JsonElement,
        cacheTimeSec: Int = 60,
        personal: Boolean = false,
        button: Pair<String, String>? = null,
    ): Boolean {
        val body = buildJsonObject {
            put("inline_query_id", JsonPrimitive(queryId))
            put("results", results)
            put("cache_time", JsonPrimitive(cacheTimeSec))
            if (personal) put("is_personal", JsonPrimitive(true))
            button?.let { (text, start) ->
                put("button", buildJsonObject {
                    put("text", JsonPrimitive(text))
                    put("start_parameter", JsonPrimitive(start))
                })
            }
        }
        return postJson("answerInlineQuery", body) != null
    }

    /**
     * Загружает фото в [chatId] без звука, удаляет сообщение и отдаёт
     * `file_id` крупнейшего размера — по нему фото можно потом показывать
     * где угодно, не загружая заново. null — Telegram не принял.
     */
    suspend fun uploadPhoto(chatId: Long, bytes: ByteArray, fileName: String): String? {
        val parsed = runCatching {
            val response = client.submitFormWithBinaryData(endpoint("sendPhoto"), formData {
                append("chat_id", chatId.toString())
                append("disable_notification", "true")
                append("photo", bytes, Headers.build {
                    append(HttpHeaders.ContentType, "image/jpeg")
                    append(HttpHeaders.ContentDisposition, "filename=\"$fileName\"")
                })
            })
            json.parseToJsonElement(response.bodyAsText()).jsonObject
        }.getOrElse {
            if (it is CancellationException) throw it
            log.warn("Telegram API sendPhoto упал с исключением: ${redactSecrets(it.message.orEmpty())}")
            return null
        }
        val result = parsed["result"] as? JsonObject
        if (result == null) {
            log.warn("Telegram API sendPhoto вернул ошибку: $parsed")
            return null
        }
        val fileId = (result["photo"] as? JsonArray)?.lastOrNull()?.jsonObject?.get("file_id")?.let { (it as? JsonPrimitive)?.contentOrNull }
        (result["message_id"] as? JsonPrimitive)?.contentOrNull?.let { messageId ->
            postJson("deleteMessage", buildJsonObject {
                put("chat_id", JsonPrimitive(chatId))
                put("message_id", JsonPrimitive(messageId.toLong()))
            })
        }
        return fileId
    }

    private suspend fun postJson(method: String, body: JsonObject, onErrorCode: (Int?) -> Unit = {}): JsonObject? {
        val sample = Timer.start(registry)
        var outcome = "ok"
        try {
            val response = client.post(endpoint(method)) {
                contentType(ContentType.Application.Json)
                setBody(json.encodeToString(JsonObject.serializer(), body))
            }
            val text = response.bodyAsText()
            val parsed = runCatching { json.parseToJsonElement(text).jsonObject }.getOrElse {
                // Ответил не Telegram, а шлюз перед ним: его код – не отказ получателя, повтор
                // поможет. После 200 и 504 сообщение могло и дойти.
                log.warn("Telegram API $method: не JSON, HTTP ${response.status.value}")
                outcome = "bad_response"
                if (!response.status.isSuccess() && response.status != HttpStatusCode.GatewayTimeout) onErrorCode(null)
                return null
            }
            // Правка на то же самое – не отказ: в сообщении уже то, что нужно.
            val unchanged = (parsed["description"] as? JsonPrimitive)?.contentOrNull?.contains("message is not modified") == true
            return if (unchanged || (parsed["ok"] as? JsonPrimitive)?.booleanOrNull == true) {
                parsed
            } else {
                log.warn("Telegram API $method вернул ошибку: $text")
                outcome = "api_error"
                onErrorCode((parsed["error_code"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull())
                null
            }
        } catch (e: CancellationException) {
            outcome = "cancelled"
            throw e
        } catch (e: Throwable) {
            // Сообщения исключений клиента несут URL запроса, а в нём токен бота.
            log.warn("Telegram API $method упал с исключением: ${redactSecrets(e.message.orEmpty())}")
            outcome = "exception"
            // Соединения не было – запрос точно не ушёл.
            if (e is java.net.ConnectException || e is java.net.NoRouteToHostException || e is java.net.UnknownHostException) onErrorCode(null)
            return null
        } finally {
            registry.counter("bot_send_total", "method", method, "outcome", outcome).increment()
            sample.stop(registry.timer("bot_send_seconds", "method", method, "outcome", outcome))
        }
    }
}
