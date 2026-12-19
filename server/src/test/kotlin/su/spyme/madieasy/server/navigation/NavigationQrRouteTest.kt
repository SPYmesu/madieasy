package su.spyme.madieasy.server.navigation

import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.install
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.plugins.ratelimit.RateLimit
import su.spyme.madieasy.server.plugins.perIp
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.routing.routing
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import su.spyme.madieasy.data.export.QrEncoder
import su.spyme.madieasy.data.export.QrSvgRenderer
import su.spyme.madieasy.data.link.ShareLink
import su.spyme.madieasy.data.link.parseShareLink
import su.spyme.madieasy.data.link.url
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class NavigationQrRouteTest {

    private val service = NavigationService.fromClasspath("nav-fixture")
    private val baseUrl = "https://madieasy.example"

    private fun ApplicationTestBuilder.configure() {
        application {
            install(ContentNegotiation) { json() }
            install(RateLimit) { perIp("nav-route") }
            routing { navigationRoutes(service, baseUrl) }
        }
    }

    @Test
    fun `GET qr отдаёт самодостаточный SVG`() = testApplication {
        configure()
        val response = client.get("/api/navigation/qr?from=room-101-glk&to=room-201-glk&client=web")

        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals("image/svg+xml", response.headers[HttpHeaders.ContentType]?.substringBefore(';'))

        val body = response.bodyAsText()
        assertTrue(body.startsWith("<svg"), "ожидали SVG, получили: ${body.take(40)}")
        assertTrue("linearGradient" in body, "градиент — часть фирменного стиля")
        // Логотип обязан быть вшит: SVG показывается через <img> и растеризуется на canvas,
        // внешняя картинка там не загрузится и «испортит» canvas.
        assertTrue("data:image/png;base64," in body, "логотип должен быть data:-URI")
        // Любая внешняя картинка не загрузится в <img>-режиме и «испортит» canvas, поэтому
        // все href обязаны быть data:-URI (xmlns не в счёт — это не загружаемый ресурс).
        val hrefs = Regex("""\bhref="([^"]*)"""").findAll(body).map { it.groupValues[1] }.toList()
        assertTrue(hrefs.isNotEmpty(), "логотип должен подключаться через href")
        assertTrue(hrefs.all { it.startsWith("data:") }, "внешние ссылки в SVG: $hrefs")

        assertEquals(
            "public, max-age=604800, immutable",
            response.headers[HttpHeaders.CacheControl],
            "ответ детерминирован — надо кэшировать",
        )
    }

    /**
     * Пинит всю цепочку разом: что в QR попадает короткая ссылка на наш origin с меткой
     * `nav-qr` – а не что-то другое.
     */
    @Test
    fun `в QR зашита короткая ссылка нашего origin с меткой nav-qr`() = testApplication {
        configure()
        val body = client.get("/api/navigation/qr?from=room-101-glk&to=room-201-glk&client=web").bodyAsText()

        val expectedUrl = ShareLink.Route("room-101-glk", "room-201-glk", ref = "nav-qr").url(baseUrl)
        assertTrue(expectedUrl.startsWith("$baseUrl/link/nav/"), expectedUrl)
        val expected = QrSvgRenderer.render(QrEncoder.encode(expectedUrl), logoDataUri = QrLogo.dataUri)
        assertEquals(expected, body)
    }

    @Test
    fun `кириллица в параметрах не ломает ссылку`() = testApplication {
        configure()
        val response = client.get("/api/navigation/qr?from=Б-317&to=Актовый&client=web")
        assertEquals(HttpStatusCode.OK, response.status)

        val expectedUrl = ShareLink.Route("Б-317", "Актовый", ref = "nav-qr").url(baseUrl)
        // Сверка с тем же url() сама по себе ничего не ловит: ссылка должна разобраться в исходную кириллицу.
        assertEquals(ShareLink.Route("Б-317", "Актовый", ref = "nav-qr"), parseShareLink(expectedUrl.removePrefix(baseUrl)))
        assertEquals(
            QrSvgRenderer.render(QrEncoder.encode(expectedUrl), logoDataUri = QrLogo.dataUri),
            response.bodyAsText(),
        )
    }

    @Test
    fun `GET qr без параметров возвращает 400`() = testApplication {
        configure()
        assertEquals(
            HttpStatusCode.BadRequest,
            client.get("/api/navigation/qr?to=room-201-glk&client=web").status,
        )
        assertEquals(
            HttpStatusCode.BadRequest,
            client.get("/api/navigation/qr?from=room-101-glk&client=web").status,
        )
    }

    @Test
    fun `слишком длинный параметр возвращает 400 и называет его в unresolved`() = testApplication {
        configure()
        val long = "я".repeat(65)
        val longFrom = client.get("/api/navigation/qr?from=$long&to=room-201-glk&client=web")
        assertEquals(HttpStatusCode.BadRequest, longFrom.status)
        assertEquals("from", unresolvedOf(longFrom.bodyAsText()))

        val longTo = client.get("/api/navigation/qr?from=room-101-glk&to=$long&client=web")
        assertEquals(HttpStatusCode.BadRequest, longTo.status)
        assertEquals("to", unresolvedOf(longTo.bodyAsText()))

        val noTo = client.get("/api/navigation/qr?from=room-101-glk&client=web")
        assertEquals("to", unresolvedOf(noTo.bodyAsText()))
    }

    private fun unresolvedOf(body: String): String? =
        Json.parseToJsonElement(body).jsonObject["unresolved"]?.jsonPrimitive?.content

    /** Гейт демо-фазы: навигация отдаётся только webapp-клиенту. */
    @Test
    fun `GET qr без client=web возвращает 404`() = testApplication {
        configure()
        assertEquals(
            HttpStatusCode.NotFound,
            client.get("/api/navigation/qr?from=room-101-glk&to=room-201-glk").status,
        )
    }
}
