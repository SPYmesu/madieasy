package su.spyme.madieasy.server.service

import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import kotlin.test.Test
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
}
