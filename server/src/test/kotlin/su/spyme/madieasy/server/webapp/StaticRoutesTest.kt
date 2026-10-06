package su.spyme.madieasy.server.webapp

import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import su.spyme.madieasy.server.plugins.configureCommon
import java.nio.file.Files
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
}
