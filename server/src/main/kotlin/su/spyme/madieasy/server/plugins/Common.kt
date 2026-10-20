package su.spyme.madieasy.server.plugins

import io.ktor.server.application.Application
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
        requestKey { call ->
            // Сначала смотрим X-Forwarded-For — публичный трафик ходит
            // через proxy-хост, и без этого заголовка мы бы лимитировали
            // по IP proxy-loopback'а, а не реального клиента. Берём последний
            // адрес: его дописал свой proxy (или целиком записал входной прокси,
            // прокси), а всё левее мог прислать клиент.
            call.request.headers["X-Forwarded-For"]?.substringAfterLast(',')?.trim()?.takeIf { it.isNotEmpty() }
                ?: call.request.local.remoteHost
        }
    }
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
    "frame-ancestors 'self' https://web.telegram.org https://*.telegram.org https://vk.com https://*.vk.com https://*.vk.ru",
    "report-uri /api/_csp",
).joinToString("; ")

fun Application.configureCommon() {
    install(DefaultHeaders) {
        header("X-Engine", "MadiEasy")
        // Скрипт или стиль с чужим типом не исполнится.
        header("X-Content-Type-Options", "nosniff")
        header("Referrer-Policy", "strict-origin-when-cross-origin")
        // Пока только наблюдаем: приложение встраивают Telegram и VK, и промах в
        // списке источников у боевой CSP — белый экран. Нарушения приходят на
        // /api/_csp и лежат в Loki (logger="CspReport"); когда там тихо — меняем
        // заголовок на Content-Security-Policy.
        header("Content-Security-Policy-Report-Only", CSP)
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
