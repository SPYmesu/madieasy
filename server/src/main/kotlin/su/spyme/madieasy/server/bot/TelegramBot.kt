package su.spyme.madieasy.server.bot

import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.micrometer.core.instrument.MeterRegistry
import io.micrometer.core.instrument.Timer
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.slf4j.LoggerFactory

/**
 * Minimal Telegram Bot API wrapper. Only the methods we actually call.
 * Full webhook handling + inline mode is wired up in [botRoutes].
 */
class TelegramBot(
    private val client: HttpClient,
    private val token: String,
    private val apiBaseUrl: String = "https://api.telegram.org",
    private val webappUrl: String,
    private val registry: MeterRegistry? = null,
) {
    private val log = LoggerFactory.getLogger("TelegramBot")
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }

    val webappBaseUrl: String get() = webappUrl

    /**
     * Bot's @username, resolved lazily on first access via getMe. Used to
     * build `t.me/<username>?startapp=…` deep-links in inline results.
     */
    @Volatile private var cachedUsername: String? = null
    val username: String get() = cachedUsername ?: "bot"

    /** Call once at startup so `username` is populated for deep-links. */
    suspend fun resolveUsername(): String? {
        val resp = postJson("getMe", buildJsonObject {})
        val result = resp?.get("result") as? JsonObject
        val name = (result?.get("username") as? JsonPrimitive)?.contentOrNull
        if (!name.isNullOrBlank()) cachedUsername = name
        return cachedUsername
    }

    private fun endpoint(method: String) = "$apiBaseUrl/bot$token/$method"

    suspend fun setWebhook(url: String): Boolean {
        val body = buildJsonObject {
            put("url", JsonPrimitive(url))
            put("drop_pending_updates", JsonPrimitive(true))
        }
        return postJson("setWebhook", body)?.let { resp ->
            (resp["ok"] as? JsonPrimitive)?.booleanOrNull == true
        } ?: false
    }

    suspend fun sendMessage(chatId: Long, text: String, replyMarkup: JsonElement? = null): Boolean {
        val body = buildJsonObject {
            put("chat_id", JsonPrimitive(chatId))
            put("text", JsonPrimitive(text))
            put("parse_mode", JsonPrimitive("HTML"))
            if (replyMarkup != null) put("reply_markup", replyMarkup)
        }
        return postJson("sendMessage", body) != null
    }

    suspend fun answerInlineQuery(queryId: String, results: JsonElement, cacheTimeSec: Int = 60): Boolean {
        val body = buildJsonObject {
            put("inline_query_id", JsonPrimitive(queryId))
            put("results", results)
            put("cache_time", JsonPrimitive(cacheTimeSec))
        }
        return postJson("answerInlineQuery", body) != null
    }

    private suspend fun postJson(method: String, body: JsonObject): JsonObject? {
        val r = registry
        val sample = r?.let { Timer.start(it) }
        var outcome = "ok"
        try {
            val response = client.post(endpoint(method)) {
                contentType(ContentType.Application.Json)
                setBody(json.encodeToString(JsonObject.serializer(), body))
            }
            val text = response.bodyAsText()
            val parsed = json.parseToJsonElement(text).jsonObject
            return if ((parsed["ok"] as? JsonPrimitive)?.booleanOrNull == true) {
                parsed
            } else {
                log.warn("Telegram API $method failed: $text")
                outcome = "api_error"
                null
            }
        } catch (e: Throwable) {
            log.warn("Telegram API $method exception: ${e.message}")
            outcome = "exception"
            return null
        } finally {
            r?.counter("bot_send_total", "method", method, "outcome", outcome)?.increment()
            sample?.stop(r?.timer("bot_send_seconds", "method", method, "outcome", outcome))
        }
    }

    private val JsonPrimitive.booleanOrNull: Boolean?
        get() = if (isString) content.toBooleanStrictOrNull() else content.toBooleanStrictOrNull()
}
