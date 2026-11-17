package su.spyme.madieasy.server.webapp

import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.encodeURLParameter
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import su.spyme.madieasy.server.plugins.configureCommon
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class StaticRoutesTest {

    private val dir = Files.createTempDirectory("webapp").toFile().apply {
        resolve("index.html").writeText(
            """<html><head><link rel="stylesheet" href="/styles/a.css"></head>""" +
                """<body><script type="module">import('/js/main.js')</script></body></html>"""
        )
        resolve("styles").mkdir(); resolve("styles/a.css").writeText("a{}")
        resolve("js/screens").mkdirs()
        resolve("js/main.js").writeText("import './screens/s.js'")
        resolve("js/screens/s.js").writeText("export {}")
    }

    @AfterTest
    fun cleanUp() {
        dir.deleteRecursively()
    }

    @Test
    fun `index ссылается на версионированные пути, а они кешируются надолго`() = testApplication {
        application {
            configureCommon()
            routing { webappRoutes(dir) }
        }
        val index = client.get("/")
        assertEquals("no-store", index.headers[HttpHeaders.CacheControl])
        val html = index.bodyAsText()
        val prefix = Regex("""href="(/v/[^/]+/)styles/a\.css"""").find(html)?.groupValues?.get(1)
            ?: error("css не переписан: $html")
        assertTrue("import('${prefix}js/main.js')" in html, html)
        assertTrue("""<link rel="modulepreload" href="${prefix}js/screens/s.js">""" in html, html)
        assertEquals(html, client.get("/index.html").bodyAsText())

        val module = client.get("${prefix}js/screens/s.js")
        assertEquals(HttpStatusCode.OK, module.status)
        assertTrue("max-age=31536000" in module.headers[HttpHeaders.CacheControl].orEmpty())
        assertEquals("no-store", client.get("/js/main.js").headers[HttpHeaders.CacheControl])

        // Любое изменение файла меняет версию.
        dir.resolve("js/screens/s.js").writeText("export const x = 1")
        assertTrue(prefix !in client.get("/").bodyAsText())
    }

    @Test
    fun `поисковику видно одно имя, robots, sitemap и честный 404`() = testApplication {
        application {
            configureCommon()
            routing { webappRoutes(dir) }
        }
        val noRedirects = createClient { followRedirects = false }
        fun HttpRequestBuilder.host(h: String) = header(HttpHeaders.Host, h)

        val www = noRedirects.get("/promo/?a=1") { host("www.madieasy.ru") }
        assertEquals(HttpStatusCode.MovedPermanently, www.status)
        assertEquals("https://madieasy.ru/promo/?a=1", www.headers[HttpHeaders.Location])

        assertEquals(null, client.get("/") { host("madieasy.ru") }.headers["X-Robots-Tag"])
        assertEquals("noindex", client.get("/") { host("madieasy.spyme.su") }.headers["X-Robots-Tag"])

        val robots = client.get("/robots.txt") { host("madieasy.ru") }
        assertEquals(HttpStatusCode.OK, robots.status)
        assertTrue("Sitemap: https://madieasy.ru/sitemap.xml" in robots.bodyAsText())
        assertTrue("Disallow: /*?startapp=" in robots.bodyAsText())
        assertTrue("<loc>https://madieasy.ru/promo/</loc>" in client.get("/sitemap.xml").bodyAsText())

        assertEquals("/promo/", noRedirects.get("/promo").headers[HttpHeaders.Location])
        assertEquals("/android/", noRedirects.get("/android").headers[HttpHeaders.Location])
        assertEquals("/ios/", noRedirects.get("/ios").headers[HttpHeaders.Location])
        assertEquals("/history/", noRedirects.get("/history").headers[HttpHeaders.Location])
        assertEquals(HttpStatusCode.NotFound, client.get("/no-such-page").status)
    }

    @Test
    fun `манифест отдаёт иконке id из Safari и не пропускает чужое`() = testApplication {
        dir.resolve("manifest.webmanifest").writeText("""{"name": "MadiEasy", "id": "/", "start_url": "/"}""")
        application {
            configureCommon()
            routing { webappRoutes(dir) }
        }
        suspend fun field(query: String, key: String = "start_url") =
            Json.parseToJsonElement(client.get("/manifest.webmanifest$query").bodyAsText()).jsonObject[key]?.jsonPrimitive?.content
        val id = "web-0f8fad5b-d9cb-469f-a165-70867728950e"

        assertEquals("/?aid=$id", field("?aid=$id"))
        assertEquals("/", field("?aid=$id", key = "id"))
        assertEquals("/?analytics=0", field("?analytics=0"))
        assertEquals("/", field(""))
        // Не id из Safari — манифест как есть, в start_url ничего не подставляется.
        for (bad in listOf("0f8fad5b-d9cb-469f-a165-70867728950e", "$id\",\"x\":\"1", "web-1")) {
            assertEquals("/", field("?aid=" + bad.encodeURLParameter()), bad)
        }
    }
}
