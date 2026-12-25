package su.spyme.madieasy.server.service

import okhttp3.Dns
import java.io.File
import java.net.InetAddress
import java.net.UnknownHostException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.time.Duration
import java.time.Instant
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

    // Часы здесь настоящие намеренно: тест должен покраснеть заранее, пока вшитые
    // промежуточные ещё действуют и есть время положить новые.
    @Test
    fun `trust anchors действуют ещё минимум 60 дней`() {
        val deadline = Instant.now().plus(Duration.ofDays(60))
        val expiring = serverAnchors().filterValues { it.notAfter.toInstant() < deadline }
            .map { (name, cert) -> "$name до ${cert.notAfter.toInstant()}" }
        assertTrue(
            expiring.isEmpty(),
            "Истекают вшитые сертификаты: $expiring. Взять актуальные промежуточные Let's Encrypt " +
                "(letsencrypt.org/certificates), положить в server/src/main/resources/certs и " +
                "composeApp/src/androidMain/res/raw, обновить TRUST_ANCHOR_RESOURCES и BUNDLED_ANCHORS.",
        )
    }

    @Test
    fun `у мобилки те же trust anchors, что у сервера`() {
        val raw = File("../composeApp/src/androidMain/res/raw")
        val mobile = raw.listFiles { f -> f.extension == "pem" }.orEmpty()
            .associate { it.name to it.inputStream().use { s -> x509.generateCertificate(s) as X509Certificate } }
        assertEquals(serverAnchors(), mobile)
    }

    private val x509 = CertificateFactory.getInstance("X.509")

    private fun serverAnchors(): Map<String, X509Certificate> = TRUST_ANCHOR_RESOURCES.associate { path ->
        path.substringAfterLast('/') to
            javaClass.classLoader.getResourceAsStream(path)!!.use { x509.generateCertificate(it) as X509Certificate }
    }

    @Test
    fun `токен бота вырезается из строки лога`() {
        val secret = "AAFakeTokenValue_with-dashes"
        val redacted = redactSecrets(
            "REQUEST: https://api.telegram.org/bot123456789:$secret/sendMessage",
        )
        assertFalse(redacted.contains(secret), "токен остался в строке: $redacted")
        assertEquals("REQUEST: https://api.telegram.org/bot<токен>/sendMessage", redacted)
    }

    @Test
    fun `номера людей в адресах MAX в лог не попадают`() {
        assertEquals(
            "REQUEST: https://max.invalid/chats/-5/members?user_ids=<id>&count=2",
            redactSecrets("REQUEST: https://max.invalid/chats/-5/members?user_ids=11%2C12%2C13&count=2"),
        )
        assertEquals("timeout [url=https://max.invalid/messages?user_id=<id>, 30 s]", redactSecrets("timeout [url=https://max.invalid/messages?user_id=42, 30 s]"))
    }

    @Test
    fun `строки без токена не трогаются`() {
        val line = "REQUEST: https://raspisanie.madi.ru/rasp/rasp_view_pdf.php?group=1bot23"
        assertEquals(line, redactSecrets(line))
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
