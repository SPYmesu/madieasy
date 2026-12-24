package su.spyme.madieasy.server.notifications

import kotlinx.datetime.Instant
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.net.URLDecoder
import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.seconds

/**
 * Проверка `Telegram.WebApp.initData` по алгоритму Telegram: ключ —
 * HMAC-SHA256 токена бота с ключом «WebAppData», подпись — HMAC-SHA256
 * отсортированных пар `key=value` (кроме `hash`) через перевод строки.
 * Без неё любой мог бы включить уведомления на чужой Telegram-id.
 * MAX подписывает `WebApp.initData` так же, своим токеном бота.
 */
object InitData {

    private val MAX_CLOCK_SKEW = 60.seconds

    /** id пользователя соцсети из подписанного [initData]; null — подпись неверна или устарела. */
    fun verify(initData: String, botToken: String, now: Instant, maxAge: Duration = 1.days): Long? {
        val params = initData.split('&').mapNotNull { pair ->
            val i = pair.indexOf('=')
            if (i <= 0) null else decode(pair.substring(0, i)) to decode(pair.substring(i + 1))
        }.toMap()
        val hash = params["hash"] ?: return null
        val checkString = params.filterKeys { it != "hash" }.toSortedMap()
            .entries.joinToString("\n") { "${it.key}=${it.value}" }
        val secret = hmac("WebAppData".toByteArray(), botToken.toByteArray())
        val expected = hmac(secret, checkString.toByteArray()).joinToString("") { "%02x".format(it) }
        if (!MessageDigest.isEqual(expected.toByteArray(), hash.lowercase().toByteArray())) return null

        val authDate = params["auth_date"]?.toLongOrNull() ?: return null
        val age = now.epochSeconds - authDate
        // Дата из будущего — подпись подделана или перехвачена с расчётом на «вечную» жизнь;
        // небольшое опережение допускаем: часы клиента и сервера не совпадают до секунды.
        if (age > maxAge.inWholeSeconds || age < -MAX_CLOCK_SKEW.inWholeSeconds) return null
        val user = params["user"] ?: return null
        return runCatching { Json.parseToJsonElement(user).jsonObject["id"]?.jsonPrimitive?.longOrNull }.getOrNull()
    }

    private fun decode(s: String) = URLDecoder.decode(s, Charsets.UTF_8)

    internal fun hmac(key: ByteArray, data: ByteArray): ByteArray =
        Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }.doFinal(data)
}
