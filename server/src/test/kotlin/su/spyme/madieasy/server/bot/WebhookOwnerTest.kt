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
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Бота ведёт один экземпляр – тот, на кого смотрит вебхук: два слали бы всё дважды и с разными базами. */
class WebhookOwnerTest {

    private fun ownerWhen(answer: String, status: HttpStatusCode = HttpStatusCode.OK, own: String = "https://own.invalid/"): String? = runBlocking {
        TelegramBot(HttpClient(MockEngine { respond(answer, status) }), "1:Z9_TEST_NONEXISTENT", "https://webapp.invalid", SimpleMeterRegistry())
            .owner(own)
    }

    private fun info(url: String) = """{"ok":true,"result":{"url":"$url","pending_update_count":0}}"""

    @Test
    fun `вебхук у другого экземпляра – владелец он`() =
        assertEquals("https://other.invalid", ownerWhen(info("https://other.invalid/bot/webhook")))

    @Test
    fun `свой вебхук, даже со старым путём, и снятый вебхук оставляют бота здесь`() {
        assertEquals(OWNER_SELF, ownerWhen(info("https://own.invalid/bot/old-path")))
        assertEquals(OWNER_NONE, ownerWhen(info("")))
        assertTrue(ownedHere(OWNER_SELF) && ownedHere(OWNER_NONE))
        assertFalse(ownedHere(null) || ownedHere("https://other.invalid"))
    }

    @Test
    fun `свой адрес узнаётся в другом написании`() {
        assertEquals(OWNER_SELF, ownerWhen(info("https://own.invalid/bot/webhook"), own = "https://Own.Invalid:443"))
        assertEquals("https://own.invalid:8443", ownerWhen(info("https://own.invalid:8443/bot/webhook")))
        assertFailsWith<IllegalArgumentException> { ownerWhen(info(""), own = "own.invalid") }
    }

    @Test
    fun `молчание Telegram не считается ответом`() {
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
        assertEquals("https://preset.invalid", testConfig().copy(notificationsUpstream = "https://preset.invalid").asCopyOf(null).notificationsUpstream)
    }

    @Test
    fun `роль меняет только ответ Telegram, копия берёт свой вебхук, но не снятый`() {
        val a = "https://a.invalid"
        val b = "https://b.invalid"
        for (started in listOf(null, OWNER_SELF, OWNER_NONE, a)) assertFalse(roleChanged(started, null))
        assertTrue(roleChanged(null, OWNER_SELF))
        assertTrue(roleChanged(null, a))
        assertTrue(roleChanged(OWNER_SELF, a))
        assertTrue(roleChanged(a, b))
        assertTrue(roleChanged(a, OWNER_SELF))
        assertFalse(roleChanged(a, OWNER_NONE))
        assertFalse(roleChanged(OWNER_NONE, OWNER_SELF))
        assertFalse(roleChanged(OWNER_SELF, OWNER_NONE))
        assertFalse(roleChanged(a, a))
    }
}
