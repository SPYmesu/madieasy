package su.spyme.madieasy.server.bot

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import kotlinx.coroutines.runBlocking
import su.spyme.madieasy.server.testConfig
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Бота ведёт один экземпляр – тот, на кого смотрит вебхук: два слали бы всё дважды и с разными базами. */
class WebhookOwnerTest {

    private fun ownerWhen(answer: String, status: HttpStatusCode = HttpStatusCode.OK): String? = runBlocking {
        TelegramBot(HttpClient(MockEngine { respond(answer, status) }), "1:Z9_TEST_NONEXISTENT", "https://webapp.invalid", SimpleMeterRegistry())
            .foreignOwner("https://own.invalid/")
    }

    private fun info(url: String) = """{"ok":true,"result":{"url":"$url","pending_update_count":0}}"""

    @Test
    fun `вебхук у другого экземпляра – владелец он`() =
        assertEquals("https://other.invalid", ownerWhen(info("https://other.invalid/bot/webhook")))

    @Test
    fun `свой вебхук, даже со старым путём, и снятый вебхук оставляют бота здесь`() {
        assertNull(ownerWhen(info("https://own.invalid/bot/old-path")))
        assertNull(ownerWhen(info("")))
    }

    @Test
    fun `молчание Telegram не гасит бота`() {
        assertNull(ownerWhen("bad gateway", HttpStatusCode.BadGateway))
        assertNull(ownerWhen("""{"ok":false,"error_code":429,"description":"Too Many Requests"}""", HttpStatusCode.TooManyRequests))
    }

    @Test
    fun `копия не держит ни токенов, ни базы и пересылает владельцу`() {
        val copy = testConfig().copy(botToken = "t", maxBotToken = "m", databaseUrl = "jdbc:x").asCopyOf("https://other.invalid")
        assertNull(copy.botToken)
        assertNull(copy.maxBotToken)
        assertNull(copy.databaseUrl)
        assertEquals("https://other.invalid", copy.notificationsUpstream)
    }
}
