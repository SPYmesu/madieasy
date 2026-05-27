package su.spyme.madieasy.server.webapp

import io.ktor.http.ContentType
import io.ktor.server.http.content.staticFiles
import io.ktor.server.response.respondFile
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import org.slf4j.LoggerFactory
import su.spyme.madieasy.server.ServerConfig
import java.io.File

private val log = LoggerFactory.getLogger("StaticRoutes")

fun Route.webappRoutes(config: ServerConfig) {
    val dir = config.webappDir
    if (!dir.isDirectory) {
        log.warn("Папка webapp не найдена: ${dir.absolutePath} — статика отдаваться не будет")
        return
    }

    // SPA-фоллбэк: любой неизвестный путь отдаёт index.html — дальше уже
    // клиентский роутер сам разбирается, куда идти.
    staticFiles("/", dir) {
        default("index.html")
    }

    // Явный /index.html — на всякий случай, чтобы не было сюрпризов.
    get("/index.html") {
        val index = File(dir, "index.html")
        if (index.isFile) call.respondFile(index)
    }
}
