package su.spyme.madieasy.server.plugins

import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.install
import io.ktor.server.plugins.ratelimit.RateLimit
import io.ktor.server.plugins.ratelimit.RateLimitName
import io.ktor.server.plugins.ratelimit.rateLimit
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Лимит «60 запросов в минуту с адреса». Каждый proxy на пути к приложению
 * (прокси) дописывает в конец X-Forwarded-For адрес, который увидел сам,
 * а вход сервер перезаписывает заголовок целиком. Значит, доверять можно только
 * последнему адресу: всё левее прислал клиент.
 */
class RateLimitKeyTest {

    private fun ApplicationTestBuilder.limited() {
        application {
            install(RateLimit) { perIp("t") }
            routing { rateLimit(RateLimitName("t")) { get("/x") { call.respondText("ok") } } }
        }
    }

    private suspend fun ApplicationTestBuilder.hit(forwardedFor: String?): HttpStatusCode =
        client.get("/x") { forwardedFor?.let { header("X-Forwarded-For", it) } }.status

    @Test
    fun `подставленные клиентом адреса слева не обходят лимит`() = testApplication {
        limited()
        // Адрес, который дописал proxy, один; всё слева подделано.
        val statuses = (1..61).map { hit("198.51.100.$it, 203.0.113.5") }

        assertEquals(60, statuses.count { it == HttpStatusCode.OK })
        assertEquals(HttpStatusCode.TooManyRequests, statuses.last())
    }

    @Test
    fun `лимит считается отдельно для каждого настоящего адреса`() = testApplication {
        limited()
        repeat(60) { hit("203.0.113.5") }

        assertEquals(HttpStatusCode.TooManyRequests, hit("203.0.113.5"))
        assertEquals(HttpStatusCode.OK, hit("203.0.113.6"))
        // Цепочка из нескольких узлов: ключ — последний.
        assertEquals(HttpStatusCode.TooManyRequests, hit("10.0.0.1, 203.0.113.5"))
    }

    @Test
    fun `без заголовка ключом служит адрес соединения`() = testApplication {
        limited()
        val statuses = (1..61).map { hit(null) }

        assertEquals(HttpStatusCode.TooManyRequests, statuses.last())
    }
}
