package su.spyme.madieasy.server.service

import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.logging.LogLevel
import io.ktor.client.plugins.logging.Logger
import io.ktor.client.plugins.logging.Logging
import okhttp3.Dns
import org.slf4j.LoggerFactory
import java.net.InetAddress
import java.net.Socket
import java.security.KeyStore
import java.security.SecureRandom
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509ExtendedTrustManager

/**
 * URL Telegram Bot API несёт токен бота прямо в пути, а плагин Logging
 * печатает URL целиком. Логи собираются и читаются сторонними
 * инструментами, поэтому токен вырезается до записи строки. MAX принимает
 * в адресе номера людей, их в логах тоже быть не должно.
 */
private val TELEGRAM_TOKEN = Regex("""bot\d+:[A-Za-z0-9_-]+""")
private val PEOPLE_IDS = Regex("""\b(user_ids?|chat_id)=[^&\s,\]]+(?:(?:,|%2C)\d+)*""")

internal fun redactSecrets(message: String): String =
    message.replace(TELEGRAM_TOKEN, "bot<токен>").replace(PEOPLE_IDS, "$1=<id>")

/**
 * Дополнительные trust anchors для raspisanie.madi.ru — пути к PEM в ресурсах.
 * Отсутствующий файл роняет не старт, а только рукопожатие с МАДИ, поэтому
 * список проверяется тестом `HttpClientFactoryTest`.
 */
internal val TRUST_ANCHOR_RESOURCES = listOf(
    "certs/isrg_root_x1.pem",
    "certs/letsencrypt_r10.pem",
    "certs/letsencrypt_r11.pem",
    "certs/letsencrypt_r12.pem",
    "certs/letsencrypt_r13.pem",
    "certs/letsencrypt_r14.pem",
    "certs/letsencrypt_yr1.pem",
    "certs/letsencrypt_yr2.pem",
    "certs/letsencrypt_yr3.pem",
)

/** Имя, для которого подменяется список адресов. */
internal const val MADI_HOST = "raspisanie.madi.ru"

/** Разбирает `MADI_EGRESS_IPS`: адреса через запятую, пустые элементы отбрасываются. */
internal fun parseEgress(raw: String?): List<String> =
    raw.orEmpty().split(',').map(String::trim).filter(String::isNotEmpty)

/**
 * Резолвер с приоритетным списком выходов к расписанию МАДИ.
 *
 * МАДИ отвечает только российским адресам, поэтому с зарубежного хоста
 * соединение идёт через транзитный адрес: он читает имя из TLS-рукопожатия и
 * доводит соединение до МАДИ, ничего не расшифровывая. Список выходов
 * задаёт `MADI_EGRESS_IPS`, порядок значим. OkHttp перебирает адреса сам
 * и переходит к следующему, когда соединение не установилось, так что
 * падение основного выхода стоит одной неудачной попытки подключения.
 *
 * Имя хоста при подмене не меняется, поэтому и метка в рукопожатии, и
 * проверка сертификата остаются привязаны к настоящему имени МАДИ: любой
 * выход обязан довести соединение до сервера с его сертификатом, подменить
 * ответ он не может.
 *
 * Пустой или целиком нерезолвящийся список означает обычный системный путь.
 */
internal fun madiDns(
    egress: List<String>,
    delegate: Dns = Dns.SYSTEM,
    resolve: (String) -> List<InetAddress> = { InetAddress.getAllByName(it).toList() },
): Dns {
    if (egress.isEmpty()) return delegate
    return object : Dns {
        override fun lookup(hostname: String): List<InetAddress> {
            if (!hostname.equals(MADI_HOST, ignoreCase = true)) return delegate.lookup(hostname)
            val resolved = egress.flatMap { host ->
                runCatching { resolve(host) }.getOrElse { emptyList() }
            }
            return resolved.ifEmpty { delegate.lookup(hostname) }
        }
    }
}

object HttpClientFactory {
    private val log = LoggerFactory.getLogger("HttpClientFactory")

    fun create(egress: List<String> = parseEgress(System.getenv("MADI_EGRESS_IPS"))): HttpClient {
        val tm = compositeTrustManager()
        val ctx = SSLContext.getInstance("TLS").apply {
            init(null, arrayOf<javax.net.ssl.TrustManager>(tm), SecureRandom())
        }
        if (egress.isNotEmpty()) log.info("Выходы к $MADI_HOST по порядку: ${egress.joinToString()}")
        return HttpClient(OkHttp) {
            engine {
                config {
                    sslSocketFactory(ctx.socketFactory, tm)
                    // Выход к МАДИ, у которого пропала связь, не отказывает, а молчит:
                    // без короткого таймаута каждый запрос ждал бы 10 с, прежде чем
                    // OkHttp перейдёт к следующему адресу из MADI_EGRESS_IPS.
                    connectTimeout(3, TimeUnit.SECONDS)
                    // А подключившись, МАДИ бывает отвечает по 20–30 с. Со стандартными 10 с
                    // свежих данных не было бы совсем; пользователя это ожидание не держит,
                    // пока в кэше есть старая запись (CacheService.STALE_WAIT).
                    addInterceptor { chain ->
                        val call = if (chain.request().url.host == MADI_HOST) chain.withReadTimeout(40, TimeUnit.SECONDS) else chain
                        call.proceed(chain.request())
                    }
                    retryOnConnectionFailure(true)
                    dns(madiDns(egress))
                }
            }
            install(Logging) {
                level = LogLevel.INFO
                logger = object : Logger {
                    private val delegate = LoggerFactory.getLogger("io.ktor.client.HttpClient")
                    override fun log(message: String) = delegate.info(redactSecrets(message))
                }
            }
            expectSuccess = false
        }
    }

    /**
     * X509ExtendedTrustManager, который сначала пробует системные
     * корневые сертификаты, а если не получилось — лезет в свой keystore
     * с промежуточными сертификатами Let's Encrypt и ISRG Root X1.
     *
     * raspisanie.madi.ru отдаёт неполную цепочку: листовой сертификат плюс
     * промежуточный из другой иерархии, издателя листа в цепочке нет. Путь по
     * системным cacerts из-за этого не строится, поэтому промежуточные лежат у
     * нас и добавляются как trust anchors — на них путь и замыкается.
     * Список пополняется, когда МАДИ переезжает на новый промежуточный: имя
     * издателя видно в `openssl s_client`, сам сертификат — на
     * letsencrypt.org/certificates.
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

        TRUST_ANCHOR_RESOURCES.forEach { path ->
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
