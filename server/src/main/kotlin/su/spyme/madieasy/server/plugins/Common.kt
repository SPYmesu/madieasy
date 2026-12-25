package su.spyme.madieasy.server.plugins

import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.install
import io.ktor.server.plugins.cachingheaders.CachingHeaders
import io.ktor.server.plugins.calllogging.CallLogging
import io.ktor.server.plugins.compression.Compression
import io.ktor.server.plugins.compression.deflate
import io.ktor.server.plugins.compression.gzip
import io.ktor.server.plugins.compression.minimumSize
import io.ktor.server.plugins.defaultheaders.DefaultHeaders
import io.ktor.server.plugins.ratelimit.RateLimitConfig
import io.ktor.server.plugins.ratelimit.RateLimitName
import io.ktor.server.request.path
import io.ktor.http.CacheControl
import io.ktor.http.content.CachingOptions
import org.slf4j.event.Level
import su.spyme.madieasy.server.webapp.SiteHost
import su.spyme.madieasy.server.webapp.VERSIONED_PREFIX
import kotlin.time.Duration.Companion.minutes

/**
 * Лимитер [name] на 60 запросов в минуту с одного IP. Регистрируется
 * внутри единственного install(RateLimit) — Ktor допускает только одну
 * установку плагина на приложение.
 */
fun RateLimitConfig.perIp(name: String) {
    register(RateLimitName(name)) {
        rateLimiter(limit = 60, refillPeriod = 1.minutes)
        requestKey { call -> call.clientAddress() }
    }
}

/**
 * Адрес клиента. Сначала смотрим X-Forwarded-For — публичный трафик ходит
 * через обратный прокси, и без этого заголовка мы видели бы адрес прокси,
 * а не реального клиента. Берём последний адрес: его дописал свой прокси (или
 * целиком записал внешний вход), а всё левее мог прислать клиент.
 */
fun ApplicationCall.clientAddress(): String =
    request.headers["X-Forwarded-For"]?.substringAfterLast(',')?.trim()?.takeIf { it.isNotEmpty() }
        ?: request.local.remoteHost

/** [address] совпадает с одним из [allowed]: адрес или подсеть IPv4 `a.b.c.d/n`. */
internal fun addressAllowed(address: String, allowed: List<String>): Boolean {
    val ip = ipv4(address) ?: return address in allowed
    return allowed.any { rule ->
        val net = ipv4(rule.substringBefore('/')) ?: return@any false
        val bits = rule.substringAfter('/', "32").toIntOrNull()?.takeIf { it in 0..32 } ?: return@any false
        val mask = if (bits == 0) 0L else (0xFFFFFFFFL shl (32 - bits)) and 0xFFFFFFFFL
        (ip and mask) == (net and mask)
    }
}

private fun ipv4(s: String): Long? {
    val parts = s.split('.')
    if (parts.size != 4) return null
    return parts.fold(0L) { acc, p -> (acc shl 8) or (p.toIntOrNull()?.takeIf { it in 0..255 } ?: return null).toLong() }
}

// Inline-скрипты есть в index.html, inline-стили ставит el(); картинки новостей
// бывают внешними; шрифты Google — только на промо-страницах.
private val CSP = listOf(
    "default-src 'self'",
    "script-src 'self' 'unsafe-inline'",
    "style-src 'self' 'unsafe-inline' https://fonts.googleapis.com",
    "font-src 'self' data: https://fonts.gstatic.com",
    "img-src 'self' data: blob: https:",
    "connect-src 'self'",
    "object-src 'none'",
    "base-uri 'self'",
    // vk.ru — мини-приложение VK на новом домене; Яндекс открывает сайт из поиска во фрейме.
    "frame-ancestors 'self' https://web.telegram.org https://*.telegram.org https://vk.com https://*.vk.com " +
        "https://vk.ru https://*.vk.ru https://max.ru https://*.max.ru https://yandex.ru https://*.yandex.ru",
    "report-uri /api/_csp",
).joinToString("; ")

fun Application.configureCommon() {
    install(DefaultHeaders) {
        header("X-Engine", "MadiEasy")
        // Скрипт или стиль с чужим типом не исполнится.
        header("X-Content-Type-Options", "nosniff")
        header("Referrer-Policy", "strict-origin-when-cross-origin")
        // Боевая с 2026-11-17, после месяца в Report-Only. Нарушения по-прежнему
        // приходят на /api/_csp и пишутся в лог (logger="CspReport"): новый
        // встраивающий сайт или источник — сюда же в список.
        header("Content-Security-Policy", CSP)
        // Без includeSubDomains: на поддоменах madieasy.ru живут чужие для
        // приложения сервисы, их HTTPS тут не гарантируем.
        header("Strict-Transport-Security", "max-age=31536000")
    }
    install(SiteHost)
    install(CallLogging) {
        level = Level.INFO
    }
    install(Compression) {
        gzip { minimumSize(1024) }
        deflate { minimumSize(1024) }
    }
    install(CachingHeaders) {
        options { call, outgoingContent ->
            // /v/<версия>/… — адрес меняется вместе с содержимым (см.
            // StaticRoutes.renderIndex), поэтому кешируем на год.
            if (call.request.path().startsWith(VERSIONED_PREFIX)) {
                return@options CachingOptions(CacheControl.MaxAge(365 * 24 * 3600, visibility = CacheControl.Visibility.Public))
            }
            val ct = outgoingContent.contentType?.withoutParameters()?.toString()?.lowercase()
            // Telegram WebView очень любит держать в кеше старые версии /js
            // и /css между сессиями. `no-cache` тут не помогает — он лишь
            // говорит «проверь, не изменилось ли». `no-store` запрещает
            // вообще что-либо хранить, что нам и нужно.
            // Ktor отдаёт js как "text/javascript" (а не стандартное
            // "application/javascript") — поэтому сверяем по строке.
            if (ct == "text/html" || ct == "text/javascript"
                || ct == "application/javascript" || ct == "text/css") {
                CachingOptions(CacheControl.NoStore(null))
            } else null
        }
    }
}
