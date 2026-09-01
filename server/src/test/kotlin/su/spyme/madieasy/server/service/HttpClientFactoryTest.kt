package su.spyme.madieasy.server.service

import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class HttpClientFactoryTest {

    @Test
    fun `все trust anchors лежат в ресурсах и парсятся`() {
        val cf = CertificateFactory.getInstance("X.509")
        TRUST_ANCHOR_RESOURCES.forEach { path ->
            val stream = javaClass.classLoader.getResourceAsStream(path)
            assertNotNull(stream, "нет ресурса $path")
            val cert = stream.use { cf.generateCertificate(it) }
            assertTrue(cert is X509Certificate, "$path — не X.509")
        }
    }

    @Test
    fun `токен бота вырезается из строки лога`() {
        val secret = "AAFakeTokenValue_with-dashes"
        val redacted = redactTelegramToken(
            "REQUEST: https://api.telegram.org/bot123456789:$secret/sendMessage",
        )
        assertFalse(redacted.contains(secret), "токен остался в строке: $redacted")
        assertEquals("REQUEST: https://api.telegram.org/bot<токен>/sendMessage", redacted)
    }

    @Test
    fun `строки без токена не трогаются`() {
        val line = "REQUEST: https://raspisanie.madi.ru/rasp/rasp_view_pdf.php?group=1bot23"
        assertEquals(line, redactTelegramToken(line))
    }
}
