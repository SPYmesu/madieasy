package su.spyme.madieasy.server.webapp

import io.ktor.http.ContentType
import io.ktor.server.http.content.staticFiles
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.RoutingCall
import io.ktor.server.routing.get
import org.slf4j.LoggerFactory
import java.io.File
import java.util.zip.CRC32

private val log = LoggerFactory.getLogger("StaticRoutes")

/** Префикс версионированной статики, см. [renderIndex]. Кеш-заголовки — в `configureCommon`. */
const val VERSIONED_PREFIX = "/v/"

fun Route.webappRoutes(dir: File) {
    if (!dir.isDirectory) {
        log.warn("Папка webapp не найдена: ${dir.absolutePath} — статика отдаваться не будет")
        return
    }

    get("/") { call.respondIndex(dir) }
    get("/index.html") { call.respondIndex(dir) }

    // Те же файлы под /v/<версия>/… — версия нужна только для ключа кеша.
    // Модули импортируют друг друга относительными путями, поэтому вся
    // цепочка main.js сама остаётся под тем же префиксом.
    staticFiles("${VERSIONED_PREFIX}{version}", dir)

    // SPA-фоллбэк: любой неизвестный путь отдаёт index.html — дальше уже
    // клиентский роутер сам разбирается, куда идти. Отдаётся как есть, без
    // версий: работает так же, только без долгого кеша.
    staticFiles("/", dir) {
        default("index.html")
    }
}

private suspend fun RoutingCall.respondIndex(dir: File) {
    val index = File(dir, "index.html")
    if (index.isFile) respondText(renderIndex(dir, index.readText()), ContentType.Text.Html)
}

/**
 * Переписывает ссылки index.html на `/v/<версия>/…` и добавляет
 * `modulepreload` на все ES-модули, чтобы браузер качал их одной волной,
 * а не тремя по мере разбора импортов.
 *
 * Версия — хеш путей, размеров и mtime файлов: webapp подкладывается
 * volume-mount'ом без рестарта сервера, поэтому считаем на каждый запрос
 * (это ~50 stat'ов). Сам index.html отдаётся с `no-store`, так что после
 * деплоя клиент сразу получает новые адреса, а старые закешированные
 * файлы просто перестают запрашиваться.
 */
internal fun renderIndex(dir: File, html: String): String {
    val files = listOf("js", "styles", "assets/vendor")
        .flatMap { File(dir, it).walk().filter(File::isFile) }
        .map { it.relativeTo(dir).invariantSeparatorsPath to it }
        .sortedBy { it.first }
    val crc = CRC32()
    for ((path, f) in files) crc.update("$path:${f.length()}:${f.lastModified()}\n".toByteArray())
    val prefix = "$VERSIONED_PREFIX${crc.value.toString(36)}/"

    val preloads = files.map { it.first }.filter { it.startsWith("js/") && it.endsWith(".js") }
        .joinToString("") { "    <link rel=\"modulepreload\" href=\"$prefix$it\">\n" }
    return html
        .replace(Regex("""(["'])/(js|styles|assets/vendor)/""")) { "${it.groupValues[1]}$prefix${it.groupValues[2]}/" }
        .replaceFirst("</head>", "$preloads</head>")
}
