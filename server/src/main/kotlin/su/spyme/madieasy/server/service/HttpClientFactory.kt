package su.spyme.madieasy.server.service

import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.plugins.logging.LogLevel
import io.ktor.client.plugins.logging.Logging
import io.ktor.serialization.kotlinx.json.json
import kotlinx.serialization.json.Json
import org.slf4j.LoggerFactory
import java.net.Socket
import java.security.KeyStore
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509ExtendedTrustManager
import javax.net.ssl.X509TrustManager

object HttpClientFactory {
    private val log = LoggerFactory.getLogger("HttpClientFactory")

    fun create(): HttpClient {
        val tm = compositeTrustManager()
        val ctx = SSLContext.getInstance("TLS").apply {
            init(null, arrayOf<javax.net.ssl.TrustManager>(tm), SecureRandom())
        }
        return HttpClient(OkHttp) {
            engine {
                config {
                    sslSocketFactory(ctx.socketFactory, tm)
                    retryOnConnectionFailure(true)
                }
            }
            install(ContentNegotiation) {
                json(Json { ignoreUnknownKeys = true })
            }
            install(Logging) {
                level = LogLevel.INFO
            }
            expectSuccess = false
        }
    }

    /**
     * X509ExtendedTrustManager, который сначала пробует системные
     * корневые сертификаты, а если не получилось — лезет в свой keystore
     * с Let's Encrypt R10..R14 и ISRG Root X1. Эти сертификаты использует
     * raspisanie.madi.ru, но в системных cacerts у JVM их может не быть.
     * Тот же список лежит в `network_security_config.xml` у Android-приложения.
     */
    private fun compositeTrustManager(): X509ExtendedTrustManager {
        val system = defaultExtendedTrustManager()
        val madiOnly = madiOnlyTrustManager()
        return object : X509ExtendedTrustManager() {
            override fun checkServerTrusted(chain: Array<out X509Certificate>, authType: String) {
                runCatching { system.checkServerTrusted(chain, authType) }
                    .recover { madiOnly.checkServerTrusted(chain, authType) }
                    .getOrThrow()
            }

            override fun checkServerTrusted(chain: Array<out X509Certificate>, authType: String, socket: Socket?) {
                runCatching { system.checkServerTrusted(chain, authType, socket) }
                    .recover { madiOnly.checkServerTrusted(chain, authType, socket) }
                    .getOrThrow()
            }

            override fun checkServerTrusted(chain: Array<out X509Certificate>, authType: String, engine: SSLEngine?) {
                runCatching { system.checkServerTrusted(chain, authType, engine) }
                    .recover { madiOnly.checkServerTrusted(chain, authType, engine) }
                    .getOrThrow()
            }

            override fun checkClientTrusted(chain: Array<out X509Certificate>, authType: String) {
                system.checkClientTrusted(chain, authType)
            }

            override fun checkClientTrusted(chain: Array<out X509Certificate>, authType: String, socket: Socket?) {
                system.checkClientTrusted(chain, authType, socket)
            }

            override fun checkClientTrusted(chain: Array<out X509Certificate>, authType: String, engine: SSLEngine?) {
                system.checkClientTrusted(chain, authType, engine)
            }

            override fun getAcceptedIssuers(): Array<X509Certificate> =
                system.acceptedIssuers + madiOnly.acceptedIssuers
        }
    }

    private fun defaultExtendedTrustManager(): X509ExtendedTrustManager {
        val tmf = TrustManagerFactory.getInstance("PKIX")
        tmf.init(null as KeyStore?)
        return tmf.trustManagers.filterIsInstance<X509ExtendedTrustManager>().firstOrNull()
            ?: throw IllegalStateException("Системный X509ExtendedTrustManager недоступен")
    }

    private fun madiOnlyTrustManager(): X509ExtendedTrustManager {
        val cf = CertificateFactory.getInstance("X.509")
        val keystore = KeyStore.getInstance(KeyStore.getDefaultType()).apply { load(null, null) }

        listOf(
            "certs/isrg_root_x1.pem",
            "certs/letsencrypt_r10.pem",
            "certs/letsencrypt_r11.pem",
            "certs/letsencrypt_r12.pem",
            "certs/letsencrypt_r13.pem",
            "certs/letsencrypt_r14.pem",
        ).forEach { path ->
            val stream = HttpClientFactory::class.java.classLoader.getResourceAsStream(path)
                ?: run {
                    log.warn("Сертификат $path не найден в classpath")
                    return@forEach
                }
            stream.use { input ->
                val cert = cf.generateCertificate(input) as X509Certificate
                keystore.setCertificateEntry(path, cert)
                log.info("Загрузил дополнительный trust anchor: ${cert.subjectX500Principal.name}")
            }
        }

        val tmf = TrustManagerFactory.getInstance("PKIX")
        tmf.init(keystore)
        return tmf.trustManagers.filterIsInstance<X509ExtendedTrustManager>().firstOrNull()
            ?: throw IllegalStateException("В keystore MADI нет X509ExtendedTrustManager")
    }
}
