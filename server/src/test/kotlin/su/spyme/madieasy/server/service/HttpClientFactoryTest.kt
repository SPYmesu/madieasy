package su.spyme.madieasy.server.service

import okhttp3.Dns
import java.net.InetAddress
import java.net.UnknownHostException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertSame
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

    @Test
    fun `список выходов разбирается и чистится`() {
        assertEquals(listOf("10.0.0.1", "10.0.0.2"), parseEgress(" 10.0.0.1 , ,10.0.0.2 "))
        assertEquals(emptyList(), parseEgress(null))
        assertEquals(emptyList(), parseEgress("  "))
    }

    @Test
    fun `пустой список выходов оставляет системный резолвер`() {
        val delegate = object : Dns { override fun lookup(hostname: String) = listOf(InetAddress.getByName("192.0.2.7")) }
        assertSame(delegate, madiDns(emptyList(), delegate))
    }

    @Test
    fun `адреса МАДИ подменяются по порядку, остальные имена не трогаются`() {
        val delegate = object : Dns { override fun lookup(hostname: String) = listOf(InetAddress.getByName("192.0.2.7")) }
        val dns = madiDns(listOf("198.51.100.1", "203.0.113.9"), delegate)

        // Порядок важен: OkHttp пробует адреса сверху вниз и на отказе берёт следующий.
        assertEquals(
            listOf("198.51.100.1", "203.0.113.9"),
            dns.lookup(MADI_HOST).map { it.hostAddress },
        )
        assertEquals(listOf("192.0.2.7"), dns.lookup("example.org").map { it.hostAddress })
    }

    @Test
    fun `нерезолвящиеся выходы откатываются на системный резолвер`() {
        val delegate = object : Dns { override fun lookup(hostname: String) = listOf(InetAddress.getByName("192.0.2.7")) }
        // Резолвер подменён: настоящий DNS в тесте не нужен (и под VPN отвечает чем попало).
        val dns = madiDns(listOf("exit-a", "exit-b"), delegate) { throw UnknownHostException(it) }
        assertEquals(listOf("192.0.2.7"), dns.lookup(MADI_HOST).map { it.hostAddress })
    }

    @Test
    fun `выход, который не резолвится, пропускается, остальные остаются по порядку`() {
        val delegate = object : Dns { override fun lookup(hostname: String) = listOf(InetAddress.getByName("192.0.2.7")) }
        val dns = madiDns(listOf("exit-a", "exit-b", "exit-c"), delegate) { host ->
            when (host) {
                "exit-a" -> listOf(InetAddress.getByName("198.51.100.1"))
                "exit-b" -> throw UnknownHostException(host)
                else -> listOf(InetAddress.getByName("203.0.113.9"))
            }
        }
        assertEquals(listOf("198.51.100.1", "203.0.113.9"), dns.lookup(MADI_HOST).map { it.hostAddress })
    }
}
