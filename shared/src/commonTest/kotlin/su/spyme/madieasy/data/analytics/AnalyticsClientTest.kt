package su.spyme.madieasy.data.analytics

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respondOk
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpMethod
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class AnalyticsClientTest {

    private val sent = mutableListOf<String>()

    private fun client(initiallyEnabled: Boolean = true): AnalyticsClient {
        val engine = MockEngine { request ->
            assertEquals(HttpMethod.Post, request.method)
            sent += request.body.toByteArray().decodeToString()
            respondOk()
        }
        return AnalyticsClient(
            httpClient = HttpClient(engine),
            endpoint = "https://example.test/api/_events",
            app = "madieasy",
            appVersion = "0",
            buildNumber = "0",
            platform = "test",
            anonymousId = "smoke-test",
            initiallyEnabled = initiallyEnabled,
        )
    }

    private fun names(): List<String> =
        Regex("\"name\":\"([^\"]+)\"").findAll(sent.joinToString()).map { it.groupValues[1] }.toList()

    @Test
    fun eventIsSentByTheFollowingFlush() = runTest {
        val analytics = client()
        repeat(200) { i ->
            analytics.event("e$i")
            analytics.flushNow()
            assertTrue("e$i" in names(), "событие e$i не ушло следующим flushNow")
        }
    }

    @Test
    fun optOutOrderSendsToggleEventThenDropsTheRest() = runTest {
        val analytics = client()
        repeat(200) { i ->
            sent.clear()
            analytics.event("before$i")
            analytics.event("toggle$i")
            analytics.flushNow()
            analytics.disable()
            analytics.event("after$i")
            analytics.flushNow()
            assertEquals(listOf("before$i", "toggle$i"), names())
            analytics.enable()
        }
    }

    @Test
    fun disableClearsQueueSynchronouslyAndLaterEventsSurvive() = runTest {
        val analytics = client()
        repeat(200) { i ->
            sent.clear()
            analytics.event("old$i")
            analytics.disable()
            analytics.enable()
            analytics.event("new$i")
            analytics.flushNow()
            assertEquals(listOf("new$i"), names())
        }
    }
}
