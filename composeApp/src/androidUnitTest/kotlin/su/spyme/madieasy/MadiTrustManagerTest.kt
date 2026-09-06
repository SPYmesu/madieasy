package su.spyme.madieasy

import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame

/**
 * `madi-chain.pem` — снимок того, что отдаёт raspisanie.madi.ru: лист
 * `*.madi.ru`, выданный YR2, и промежуточный R11, который листу не издатель.
 */
class MadiTrustManagerTest {

    private val chain: List<X509Certificate> =
        MadiTrustManagerTest::class.java.getResourceAsStream("/madi-chain.pem")!!.use { input ->
            CertificateFactory.getInstance("X.509").generateCertificates(input)
                .map { it as X509Certificate }
        }

    @Test
    fun `издатель листа берётся по caIssuers, а не из присланного звена`() {
        val requested = mutableListOf<String>()
        val downloaded = chain[1]

        val issuer = nextIssuer(chain[0], chain) { url ->
            requested += url
            downloaded
        }

        assertEquals(listOf("http://yr2.i.lencr.org/"), requested)
        assertSame(downloaded, issuer)
    }

    @Test
    fun `caIssuers читается и у промежуточного`() {
        assertEquals("http://x1.i.lencr.org/", caIssuersUrl(chain[1]))
    }
}
