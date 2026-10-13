package su.spyme.madieasy.server.bot

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import su.spyme.madieasy.server.offlineMadi
import su.spyme.madieasy.server.testConfig
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Вебхук принимает только запросы с `X-Telegram-Bot-Api-Secret-Token`, который
 * бот сам передал в setWebhook. Иначе любой, кто знает путь, мог бы слать
 * серверу поддельные обновления.
 */
class WebhookSecretTest {

    private val token = "123456:Z9_TEST_NONEXISTENT"
    private val update = """{"update_id":1,"message":{"chat":{"id":42},"text":"/start"}}"""

    private class FakeTelegram {
        val requests = CopyOnWriteArrayList<Pair<String, String>>()
        val client = HttpClient(MockEngine { request ->
            requests += request.url.encodedPath.substringAfterLast('/') to request.body.toByteArray().decodeToString()
            respond("""{"ok":true,"result":{}}""", HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
        })
    }

    private fun bot(telegram: FakeTelegram, botToken: String = token) =
        TelegramBot(telegram.client, botToken, "https://webapp.invalid", SimpleMeterRegistry())

    private fun registeredSecret(bot: TelegramBot, telegram: FakeTelegram): String? {
        runBlocking { bot.setWebhook("https://webhook.invalid/bot/webhook") }
        val body = telegram.requests.single { it.first == "setWebhook" }.second
        return Json.parseToJsonElement(body).jsonObject["secret_token"]?.jsonPrimitive?.content
    }

    @Test
    fun `setWebhook передаёт секрет, допустимый для Telegram`() {
        val telegram = FakeTelegram()
        val secret = registeredSecret(bot(telegram), telegram)

        assertNotNull(secret)
        // Telegram принимает 1–256 символов из A-Za-z0-9_-.
        assertTrue(Regex("[A-Za-z0-9_-]{1,256}").matches(secret), secret)
        assertTrue(token !in secret && token.substringAfter(':') !in secret)
    }

    @Test
    fun `секрет определяется токеном и не меняется между запусками`() {
        fun secretFor(botToken: String): String? {
            val telegram = FakeTelegram()
            return registeredSecret(bot(telegram, botToken), telegram)
        }

        assertEquals(secretFor(token), secretFor(token))
        assertNotEquals(secretFor(token), secretFor("999:Z9_OTHER"))
    }

    @Test
    fun `вебхук отвечает 403 без секрета и с чужим, и 200 с настоящим`() = testApplication {
        val telegram = FakeTelegram()
        val bot = bot(telegram)
        val secret = registeredSecret(bot, telegram)
        assertNotNull(secret)
        application { routing { botRoutes(testConfig(botToken = token), bot, offlineMadi(), SimpleMeterRegistry()) } }

        suspend fun post(header: String?) = client.post("/bot/webhook") {
            header?.let { header("X-Telegram-Bot-Api-Secret-Token", it) }
            setBody(update)
        }.status

        assertEquals(HttpStatusCode.Forbidden, post(null))
        assertEquals(HttpStatusCode.Forbidden, post("wrong"))
        assertEquals(HttpStatusCode.Forbidden, post(secret.dropLast(1)))
        assertEquals(HttpStatusCode.OK, post(secret))
    }
}
