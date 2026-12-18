package su.spyme.madieasy.server.plugins

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respondError
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.install
import io.ktor.server.plugins.ratelimit.RateLimit
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import io.micrometer.prometheusmetrics.PrometheusConfig
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry
import su.spyme.madieasy.server.news.NewsService
import su.spyme.madieasy.server.offlineMadi
import su.spyme.madieasy.server.ratings.RatingsService
import su.spyme.madieasy.server.service.RoomIndex
import su.spyme.madieasy.server.testConfig
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** `/metrics` закрыт токеном: Prometheus ходит с `Authorization: Bearer <token>`. */
class MetricsRouteTest {

    private val registry = PrometheusMeterRegistry(PrometheusConfig.DEFAULT)

    private fun ApplicationTestBuilder.app(metricsToken: String?, metricsAllow: List<String> = emptyList()) {
        val http = HttpClient(MockEngine { respondError(HttpStatusCode.BadGateway) })
        val service = offlineMadi()
        application {
            install(RateLimit) { perIp("app-events"); perIp("csp"); perIp("share-link") }
            configureSerialization()
            configureRouting(
                config = testConfig(metricsToken = metricsToken).copy(metricsAllow = metricsAllow),
                service = service,
                navigation = null,
                news = NewsService(File("news-not-there")),
                ratings = RatingsService(http, null, null, File("donors-not-there.txt")),
                bot = null,
                registry = registry,
                rooms = RoomIndex(service),
                notifications = null,
                httpClient = http,
            )
        }
    }

    private suspend fun ApplicationTestBuilder.status(authorization: String?): HttpStatusCode =
        client.get("/metrics") { authorization?.let { header(HttpHeaders.Authorization, it) } }.status

    @Test
    fun `без настроенного токена метрики отключены`() = testApplication {
        app(metricsToken = null)
        assertEquals(HttpStatusCode.ServiceUnavailable, status(null))
        // Даже с каким-то токеном: сверять не с чем.
        assertEquals(HttpStatusCode.ServiceUnavailable, status("Bearer anything"))
    }

    @Test
    fun `без токена, с чужим и в неверной форме — 401`() = testApplication {
        app(metricsToken = "s3cret")
        assertEquals(HttpStatusCode.Unauthorized, status(null))
        assertEquals(HttpStatusCode.Unauthorized, status("Bearer wrong"))
        assertEquals(HttpStatusCode.Unauthorized, status("Bearer "))
        assertEquals(HttpStatusCode.Unauthorized, status("bearer s3cret"))
        assertEquals(HttpStatusCode.Unauthorized, status("s3cret"))
        assertEquals(HttpStatusCode.Unauthorized, status("Basic s3cret"))
    }

    @Test
    fun `с верным токеном отдаются метрики`() = testApplication {
        app(metricsToken = "s3cret")
        registry.counter("z9_probe_total").increment()

        val response = client.get("/metrics") { header(HttpHeaders.Authorization, "Bearer s3cret") }

        assertEquals(HttpStatusCode.OK, response.status)
        assertTrue("z9_probe_total" in response.bodyAsText())
    }

    @Test
    fun `неудачные попытки считаются с причиной`() = testApplication {
        app(metricsToken = "s3cret")
        status(null)
        status("Bearer wrong")
        status("Bearer wrong")

        assertEquals(1.0, registry.get("metrics_auth_failed_total").tag("reason", "missing").counter().count())
        assertEquals(2.0, registry.get("metrics_auth_failed_total").tag("reason", "wrong").counter().count())
    }

    @Test
    fun `со списком адресов пускает только из него, даже с верным токеном`() = testApplication {
        app(metricsToken = "s3cret", metricsAllow = listOf("192.0.2.0/24", "198.51.100.1"))
        suspend fun from(ip: String) = client.get("/metrics") {
            header(HttpHeaders.Authorization, "Bearer s3cret")
            // Левее – что прислал клиент, последний адрес дописывает свой прокси.
            header("X-Forwarded-For", "198.51.100.1, $ip")
        }.status

        assertEquals(HttpStatusCode.OK, from("192.0.2.1"))
        assertEquals(HttpStatusCode.OK, from("198.51.100.1"))
        assertEquals(HttpStatusCode.Forbidden, from("203.0.113.1"))
        assertEquals(HttpStatusCode.Forbidden, from("198.51.100.12"))
    }
}
