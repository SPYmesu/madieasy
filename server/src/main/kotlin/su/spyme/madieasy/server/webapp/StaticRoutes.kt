package su.spyme.madieasy.server.webapp

import io.ktor.http.ContentType
import io.ktor.server.http.content.staticFiles
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.RoutingCall
import io.ktor.server.routing.get
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.slf4j.LoggerFactory
import java.io.File
import java.util.zip.CRC32

private val log = LoggerFactory.getLogger("StaticRoutes")

/** Префикс версионированной статики, см. [renderIndex]. Кеш-заголовки — в `configureCommon`. */
const val VERSIONED_PREFIX = "/v/"

fun Route.webappRoutes(dir: File, sitemapPages: suspend () -> List<String> = { emptyList() }) {
    if (!dir.isDirectory) {
        log.warn("Папка webapp не найдена: ${dir.absolutePath} — статика отдаваться не будет")
        return
    }

    get("/") { call.respondIndex(dir) }
    get("/index.html") { call.respondIndex(dir) }
    get("/manifest.webmanifest") { call.respondManifest(dir) }
    seoRoutes(sitemapPages)

    // Те же файлы под /v/<версия>/… — версия нужна только для ключа кеша.
    // Модули импортируют друг друга относительными путями, поэтому вся
    // цепочка main.js сама остаётся под тем же префиксом.
    staticFiles("${VERSIONED_PREFIX}{version}", dir)

    // Без SPA-фоллбэка: экраны живут в `#`, путь у приложения всегда `/`,
    // а неизвестный адрес — честный 404, иначе поисковик видит дубли главной.
    staticFiles("/", dir)
}

internal suspend fun RoutingCall.respondIndex(dir: File, transform: (String) -> String = { it }) {
    val index = File(dir, "index.html")
    if (index.isFile) respondText(transform(renderIndex(dir, index.readText())), ContentType.Text.Html)
}

private val SAFARI_ID = Regex("web-[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")

/**
 * Иконка на главном экране iOS живёт со своим хранилищем, отдельно от
 * Safari, и завела бы новый id аналитики. Safari ставит ссылку на манифест
 * со своим id (или отказом от аналитики), и иконка получает его в
 * start_url (`pointManifestAtId` в webapp/js/analytics.js). В JSON уходит
 * только id своего формата — иначе через параметр подставили бы что угодно.
 */
private suspend fun RoutingCall.respondManifest(dir: File) {
    val file = File(dir, "manifest.webmanifest")
    if (!file.isFile) return
    val aid = request.queryParameters["aid"]?.takeIf(SAFARI_ID::matches)
    val start = when {
        aid != null -> "/?aid=$aid"
        request.queryParameters["analytics"] == "0" -> "/?analytics=0"
        else -> null
    }
    val text = file.readText()
    val body = if (start == null) text
    else JsonObject(Json.parseToJsonElement(text).jsonObject + ("start_url" to JsonPrimitive(start))).toString()
    respondText(body, ContentType("application", "manifest+json"))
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
