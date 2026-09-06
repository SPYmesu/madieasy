package su.spyme.madieasy

import android.content.Context
import kotlinx.serialization.json.JsonPrimitive
import su.spyme.madieasy.di.AppDependencies
import java.net.HttpURLConnection
import java.net.Socket
import java.net.URL
import java.security.KeyStore
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.concurrent.ConcurrentHashMap
import javax.net.ssl.SSLEngine
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509ExtendedTrustManager

/**
 * raspisanie.madi.ru отдаёт неполную цепочку: лист выдан промежуточным из
 * новой иерархии Let's Encrypt, а досылается промежуточный из старой —
 * издателя листа в цепочке нет. Android, в отличие от iOS, недостающие
 * звенья сам не докачивает, поэтому путь доверия не строится и падает
 * всё, что тянется у МАДИ.
 *
 * Этот trust manager делает то же, что Security.framework на iOS: если
 * системная проверка не прошла, идёт от листа вверх по издателям, забирая
 * недостающие звенья по ссылке caIssuers из расширения Authority
 * Information Access самого сертификата, и после каждого звена повторяет
 * системную проверку. Цепочка так замыкается на корень из системного
 * хранилища, и смена промежуточного у Let's Encrypt перестаёт требовать
 * обновления приложения.
 *
 * Последний рубеж — вшитые в ресурсы промежуточные и корневой: они
 * выручают, когда за caIssuers сходить не удалось.
 *
 * Скачанное звено проверяется подписью наравне с остальной цепочкой,
 * поэтому загрузка по обычному HTTP (так требуют caIssuers-ссылки) ничего
 * не ослабляет: подменённый сертификат путь до доверенного корня не даст.
 */

/** Расширение Authority Information Access. */
private const val AIA_OID = "1.3.6.1.5.5.7.1.1"

/**
 * DER-кодировка OID caIssuers (1.3.6.1.5.5.7.48.2) — метод доступа внутри
 * AccessDescription. Следом за ним лежит accessLocation, из которого нужен
 * вариант uniformResourceIdentifier (контекстный тег [6], он же 0x86).
 * Второй метод доступа в этом же расширении — OCSP, его ссылка не нужна.
 */
private val CA_ISSUERS_OID = byteArrayOf(0x06, 0x08, 0x2B, 0x06, 0x01, 0x05, 0x05, 0x07, 0x30, 0x02)

private const val URI_TAG = 0x86.toByte()

/** Сколько звеньев готовы добрать: лист → промежуточный → кросс-подпись корня. */
private const val MAX_AIA_HOPS = 3

private const val AIA_TIMEOUT_MS = 3000

private val BUNDLED_ANCHORS = listOf(
    R.raw.isrg_root_x1,
    R.raw.letsencrypt_r10,
    R.raw.letsencrypt_r11,
    R.raw.letsencrypt_r12,
    R.raw.letsencrypt_r13,
    R.raw.letsencrypt_r14,
    R.raw.letsencrypt_yr1,
    R.raw.letsencrypt_yr2,
    R.raw.letsencrypt_yr3,
)

internal fun madiTrustManager(context: Context): X509ExtendedTrustManager =
    AiaTrustManager(trustManagerFrom(systemAnchors()), trustManagerFrom(bundledAnchors(context)))

/** Ссылка caIssuers из расширения AIA — где лежит издатель этого сертификата. */
internal fun caIssuersUrl(cert: X509Certificate): String? =
    cert.getExtensionValue(AIA_OID)?.let(::parseCaIssuersUrl)

/**
 * Вытаскивает caIssuers-ссылку из DER расширения AIA. Полноценный разбор
 * ASN.1 тут не нужен: достаточно найти OID метода доступа и прочитать
 * идущую следом строку URI.
 */
internal fun parseCaIssuersUrl(extension: ByteArray): String? {
    var i = indexOfBytes(extension, CA_ISSUERS_OID)
    if (i < 0) return null
    i += CA_ISSUERS_OID.size
    if (i + 1 >= extension.size || extension[i] != URI_TAG) return null
    val length = extension[i + 1].toInt() and 0xFF
    // Длинная форма длины (старший бит) у ссылок не встречается — URL короче 128 байт.
    if (length > 0x7F || i + 2 + length > extension.size) return null
    val url = String(extension, i + 2, length, Charsets.US_ASCII)
    return url.takeIf { it.startsWith("http://") || it.startsWith("https://") }
}

/**
 * Издатель [current]: сначала среди присланного сервером, потом по
 * caIssuers. Присланное звено может оказаться чужим — тогда оно
 * пропускается, и цепочка достраивается настоящим издателем.
 */
internal fun nextIssuer(
    current: X509Certificate,
    chain: List<X509Certificate>,
    fetch: (String) -> X509Certificate?,
): X509Certificate? {
    if (current.issuerX500Principal == current.subjectX500Principal) return null
    chain.firstOrNull { it !== current && it.subjectX500Principal == current.issuerX500Principal }
        ?.let { return it }
    return caIssuersUrl(current)?.let(fetch)
}

private fun indexOfBytes(haystack: ByteArray, needle: ByteArray): Int {
    outer@ for (start in 0..haystack.size - needle.size) {
        for (offset in needle.indices) {
            if (haystack[start + offset] != needle[offset]) continue@outer
        }
        return start
    }
    return -1
}

private class AiaTrustManager(
    private val system: X509ExtendedTrustManager,
    private val bundled: X509ExtendedTrustManager,
) : X509ExtendedTrustManager() {

    /** Скачанные звенья живут до перезапуска процесса — они меняются раз в годы. */
    private val fetched = ConcurrentHashMap<String, X509Certificate>()

    /** Исходы, о которых уже отчитались: событие нужно одно на запуск, а не на каждое соединение. */
    private val reported = ConcurrentHashMap.newKeySet<String>()

    override fun checkServerTrusted(chain: Array<out X509Certificate>, authType: String) =
        trust(chain) { path, tm -> tm.checkServerTrusted(path, authType) }

    override fun checkServerTrusted(chain: Array<out X509Certificate>, authType: String, socket: Socket?) =
        trust(chain) { path, tm -> tm.checkServerTrusted(path, authType, socket) }

    override fun checkServerTrusted(chain: Array<out X509Certificate>, authType: String, engine: SSLEngine?) =
        trust(chain) { path, tm -> tm.checkServerTrusted(path, authType, engine) }

    override fun checkClientTrusted(chain: Array<out X509Certificate>, authType: String) =
        system.checkClientTrusted(chain, authType)

    override fun checkClientTrusted(chain: Array<out X509Certificate>, authType: String, socket: Socket?) =
        system.checkClientTrusted(chain, authType, socket)

    override fun checkClientTrusted(chain: Array<out X509Certificate>, authType: String, engine: SSLEngine?) =
        system.checkClientTrusted(chain, authType, engine)

    override fun getAcceptedIssuers(): Array<X509Certificate> =
        system.acceptedIssuers + bundled.acceptedIssuers

    private fun trust(
        chain: Array<out X509Certificate>,
        check: (Array<X509Certificate>, X509ExtendedTrustManager) -> Unit,
    ) {
        val given = chain.toList()
        val original = given.toTypedArray()
        runCatching { check(original, system) }.onSuccess { return }

        val leaf = given.firstOrNull() ?: throw CertificateException("Пустая цепочка сертификатов")
        val path = mutableListOf(leaf)
        var hops = 0
        while (hops++ < MAX_AIA_HOPS) {
            val issuer = nextIssuer(path.last(), given, ::downloadIssuer) ?: break
            path += issuer
            runCatching { check(path.toTypedArray(), system) }.onSuccess {
                report("aia", path.size - 1)
                return
            }
        }

        check(original, bundled)
        report("bundled", 0)
    }

    /**
     * Сообщает, что цепочку пришлось чинить: `outcome=aia` — звенья добраны
     * по caIssuers, `outcome=bundled` — выручил вшитый набор, то есть за
     * caIssuers сходить не вышло и набор пора проверить. `count` — сколько
     * звеньев в цепочке недоставало. Одно событие на исход за запуск:
     * соединений к МАДИ за сессию много, а новость одна.
     */
    private fun report(outcome: String, missingLinks: Int) {
        if (!reported.add(outcome)) return
        runCatching {
            AppDependencies.analytics.event(
                name = "tls_chain_repaired",
                extra = mapOf(
                    "outcome" to JsonPrimitive(outcome),
                    "count" to JsonPrimitive(missingLinks),
                ),
            )
        }
    }

    private fun downloadIssuer(url: String): X509Certificate? {
        fetched[url]?.let { return it }
        val cert = runCatching {
            val connection = URL(url).openConnection() as HttpURLConnection
            connection.connectTimeout = AIA_TIMEOUT_MS
            connection.readTimeout = AIA_TIMEOUT_MS
            connection.inputStream.use { readCertificate(it) }
        }.getOrNull() ?: return null
        fetched[url] = cert
        return cert
    }
}

/**
 * Только предустановленные в системе корневые сертификаты, без добавленных
 * пользователем. Ровно так же ведёт себя платформенная проверка по
 * `network_security_config`, которую мы подменяем своей, — приложение не
 * начинает доверять сертификату отладочного прокси только потому, что
 * появился этот trust manager.
 *
 * Если хранилище недоступно, остаётся набор по умолчанию (`null`).
 */
private fun systemAnchors(): KeyStore? = runCatching {
    val android = KeyStore.getInstance("AndroidCAStore").apply { load(null, null) }
    KeyStore.getInstance(KeyStore.getDefaultType()).apply {
        load(null, null)
        android.aliases().asSequence()
            .filter { it.startsWith("system:") }
            .forEach { alias -> setCertificateEntry(alias, android.getCertificate(alias)) }
    }
}.getOrNull()

private fun bundledAnchors(context: Context): KeyStore {
    val store = KeyStore.getInstance(KeyStore.getDefaultType()).apply { load(null, null) }
    BUNDLED_ANCHORS.forEach { resId ->
        runCatching {
            val cert = context.resources.openRawResource(resId).use { readCertificate(it) }
            store.setCertificateEntry(cert.subjectX500Principal.name, cert)
        }
    }
    return store
}

private fun readCertificate(input: java.io.InputStream): X509Certificate =
    CertificateFactory.getInstance("X.509").generateCertificate(input) as X509Certificate

/** `null` вместо хранилища — системные корневые сертификаты. */
private fun trustManagerFrom(store: KeyStore?): X509ExtendedTrustManager =
    TrustManagerFactory.getInstance("PKIX").apply { init(store) }
        .trustManagers.filterIsInstance<X509ExtendedTrustManager>().firstOrNull()
        ?: throw IllegalStateException("X509ExtendedTrustManager недоступен")
