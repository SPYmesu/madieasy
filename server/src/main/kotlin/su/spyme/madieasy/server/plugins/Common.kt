package su.spyme.madieasy.server.plugins

import io.ktor.http.ContentType
import io.ktor.server.application.Application
import io.ktor.server.application.install
import io.ktor.server.plugins.cachingheaders.CachingHeaders
import io.ktor.server.plugins.calllogging.CallLogging
import io.ktor.server.plugins.compression.Compression
import io.ktor.server.plugins.compression.deflate
import io.ktor.server.plugins.compression.gzip
import io.ktor.server.plugins.compression.minimumSize
import io.ktor.server.plugins.defaultheaders.DefaultHeaders
import io.ktor.http.CacheControl
import io.ktor.http.content.CachingOptions
import org.slf4j.event.Level

fun Application.configureCommon() {
    install(DefaultHeaders) {
        header("X-Engine", "MadiEasy")
    }
    install(CallLogging) {
        level = Level.INFO
    }
    install(Compression) {
        gzip { minimumSize(1024) }
        deflate { minimumSize(1024) }
    }
    install(CachingHeaders) {
        options { _, outgoingContent ->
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
