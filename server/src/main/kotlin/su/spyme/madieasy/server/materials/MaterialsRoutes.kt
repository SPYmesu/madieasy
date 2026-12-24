package su.spyme.madieasy.server.materials

import io.ktor.client.HttpClient
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.encodeURLParameter
import io.ktor.server.request.uri
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytesWriter
import io.ktor.server.response.respondFile
import io.ktor.server.routing.Route
import io.ktor.server.routing.RoutingCall
import io.ktor.server.routing.get
import io.ktor.server.routing.route
import io.ktor.utils.io.copyTo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.datetime.Clock
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import org.slf4j.LoggerFactory

private val log = LoggerFactory.getLogger("MaterialsRoutes")
private val MOSCOW = TimeZone.of("Europe/Moscow")

/**
 * Материалы МАДИ и пересдачи. Экземпляр со своим каталогом отвечает сам,
 * остальные пересылают запрос на [upstream] — файлы потоком, не держа в памяти.
 *
 *  - `GET /api/materials/search?q=&kafedra=` — поиск;
 *  - `GET /api/materials/kafedras` — кафедры с числом документов;
 *  - `GET /api/materials/subject?name=` — кафедры предмета из расписания;
 *  - `GET /api/materials/{id}/file` — сам документ;
 *  - `GET /api/retakes?group=&teacher=` — будущие пересдачи.
 */
fun Route.materialsRoutes(service: MaterialsService, upstream: String?, client: HttpClient) {
    if (!service.available) {
        if (upstream != null) {
            get("/api/materials/{...}") { call.forwardTo(upstream, client) }
            get("/api/retakes") { call.forwardTo(upstream, client) }
        }
        return
    }
    route("/api/materials") {
        get("/search") {
            val q = call.request.queryParameters["q"].orEmpty().take(200)
            call.respond(service.search(q, call.request.queryParameters["kafedra"]))
        }
        get("/kafedras") { call.respond(service.kafedras()) }
        get("/subject") {
            call.respond(service.kafedrasOf(call.request.queryParameters["name"].orEmpty()))
        }
        get("/{id}/file") {
            val (doc, file) = service.document(call.parameters["id"].orEmpty())
                ?: return@get call.respond(HttpStatusCode.NotFound)
            // Название кириллическое: в кавычках — ASCII-запаска, настоящее имя по RFC 5987.
            val name = doc.title.filter { it.isLetterOrDigit() || it in " -_.," }.trim().take(80).ifEmpty { doc.id }
            call.response.header(
                HttpHeaders.ContentDisposition,
                "inline; filename=\"${doc.id}.${doc.ext}\"; filename*=UTF-8''${name.encodeURLParameter()}.${doc.ext}",
            )
            call.response.header(HttpHeaders.CacheControl, "public, max-age=86400")
            call.respondFile(file)
        }
    }
    get("/api/retakes") {
        val p = call.request.queryParameters
        val today = Clock.System.now().toLocalDateTime(MOSCOW).date
        // Пустой список клиент примет за «пересдач нет», поэтому битый файл – явная ошибка.
        val list = try {
            withContext(Dispatchers.IO) { service.retakes(p["group"], p["teacher"], today) }
        } catch (_: RetakesUnavailableException) {
            return@get call.respond(HttpStatusCode.ServiceUnavailable)
        }
        call.respond(list)
    }
}

internal suspend fun RoutingCall.forwardTo(upstream: String, client: HttpClient) {
    runCatching {
        client.prepareGet(upstream + request.uri).execute { upstreamResponse ->
            upstreamResponse.headers[HttpHeaders.ContentDisposition]?.let { response.header(HttpHeaders.ContentDisposition, it) }
            val type = upstreamResponse.headers[HttpHeaders.ContentType]?.let(ContentType::parse)
                ?: ContentType.Application.OctetStream
            respondBytesWriter(type, upstreamResponse.status) { upstreamResponse.bodyAsChannel().copyTo(this) }
        }
    }.onFailure {
        log.warn("Материалы: экземпляр с каталогом не ответил: ${it.message}")
        // Если ответ уже начали писать, второй не уйдёт — соединение просто оборвётся.
        runCatching { respond(HttpStatusCode.BadGateway) }
    }
}
