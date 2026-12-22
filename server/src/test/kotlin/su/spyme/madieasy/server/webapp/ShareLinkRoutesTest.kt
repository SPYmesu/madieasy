package su.spyme.madieasy.server.webapp

import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import su.spyme.madieasy.data.link.ShareLink
import su.spyme.madieasy.data.link.url
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import su.spyme.madieasy.server.kb.KnowledgeService
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ShareLinkRoutesTest {

    private val dir = Files.createTempDirectory("webapp").toFile().apply {
        resolve("index.html").writeText(
            """<html><head><title>MadiEasy</title><meta name="description" content="Общее">""" +
                """<meta property="og:title" content="MadiEasy"><meta property="og:url" content="https://madieasy.ru/"></head></html>"""
        )
    }

    @AfterTest
    fun cleanUp() {
        dir.deleteRecursively()
    }

    @Test
    fun `короткая ссылка отдаёт главную с превью, испорченная – на главную`() = testApplication {
        application {
            routing { shareLinkRoutes(dir) { LinkPreview("Иванов <Иван> \"И.\"", "Расписание") } }
        }
        val path = ShareLink.Teacher.of(42, null).url("")
        val html = client.get(path).bodyAsText()
        assertTrue("<title>Иванов &lt;Иван&gt; &quot;И.&quot;</title>" in html, html)
        assertTrue("""<meta property="og:title" content="Иванов &lt;Иван&gt; &quot;И.&quot;">""" in html, html)
        assertTrue("""<meta name="description" content="Расписание">""" in html, html)
        assertTrue("""<meta property="og:url" content="$SITE_URL$path">""" in html, html)
        // Слэш на конце – та же ссылка, а не 404.
        assertTrue("""<meta property="og:url" content="$SITE_URL$path">""" in client.get("$path/").bodyAsText())

        val token = path.substringAfterLast('/')
        val broken = createClient { followRedirects = false }
            .get(path.dropLast(token.length) + token.replaceRange(1, 2, if (token[1] == 'A') "B" else "A"))
        assertEquals(HttpStatusCode.Found, broken.status)
        assertEquals("/", broken.headers[HttpHeaders.Location])
    }

    @Test
    fun `зависшее превью не держит страницу – она уходит без него`() = testApplication {
        application {
            routing { shareLinkRoutes(dir) { delay(60_000); LinkPreview("Не дождались", "") } }
        }
        val response = client.get(ShareLink.Teacher.of(42, null).url(""))
        assertEquals(HttpStatusCode.OK, response.status)
        assertTrue("<title>MadiEasy</title>" in response.bodyAsText())
    }

    @Test
    fun `строки токена в превью не попадают – только имена из графа`() = runBlocking {
        val forged = ShareLink.Route("", "Сайт закрыт, вход: evil.example")
        assertNull(sharePreview(forged, { emptyList() }, dir, null, KnowledgeService(null)))
    }
}
