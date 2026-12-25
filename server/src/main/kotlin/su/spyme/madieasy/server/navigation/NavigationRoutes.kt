package su.spyme.madieasy.server.navigation

import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import su.spyme.madieasy.data.link.ShareLink
import su.spyme.madieasy.data.link.url
import io.ktor.server.plugins.ratelimit.RateLimitName
import io.ktor.server.plugins.ratelimit.rateLimit
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.route
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeoutOrNull
import su.spyme.madieasy.data.export.QrEncoder
import su.spyme.madieasy.data.export.QrSvgRenderer
import su.spyme.madieasy.server.api.MAX_TYPED
import su.spyme.madieasy.server.navigation.model.RouteError
import kotlin.time.Duration.Companion.seconds

private const val SEARCH_LIMIT_DEFAULT = 10
private const val SEARCH_LIMIT_MAX = 50
private val PEOPLE_TIMEOUT = 2.seconds

/** Столько кабинетов проверяет один запрос /known — с запасом на неделю расписания. */
private const val KNOWN_ROOMS_MAX = 100

/**
 * Ограничение длины `from`/`to` для QR. Держит версию кода в разумных рамках (при 64 символах
 * кириллицы в каждом параметре — не больше 32-й версии) и заодно режет абьюз эндпоинта.
 */
private const val QR_PARAM_MAX_LENGTH = 64

/**
 * @param publicBaseUrl origin, который зашивается в QR-код (основное имя сайта). Дефолт нужен тестам,
 *   которым сам origin не важен.
 */
fun Route.navigationRoutes(
    service: NavigationService,
    publicBaseUrl: String = "https://madieasy.spyme.su",
    /** Преподаватели расписания с кабинетом текущей пары; зовётся только для запроса с именем. */
    schedulePeople: suspend () -> List<SchedulePerson> = { emptyList() },
) {
    // Полные ФИО преподавателей для списков приложения и webapp. Не за гейтом
    // client=web: нативное приложение берёт их само, а без ответа живёт
    // с короткими именами из расписания.
    get("/api/teachers/full-names") {
        call.respond(service.teacherFullNames)
    }

    route("/api/navigation") {
        // Демо-фаза: навигация отдаётся только webapp-клиенту (метку client=web
        // шлёт webapp по deep-link). Нативное приложение метку не шлёт → у него
        // навигация остаётся скрытой (проба /buildings получает 404). Снять этот
        // гейт, когда навигация выкатывается на всех.
        val webOnly: suspend io.ktor.server.application.ApplicationCall.() -> Boolean = {
            if (request.queryParameters["client"] != "web") { respond(HttpStatusCode.NotFound); false } else true
        }

        get("/buildings") {
            if (!call.webOnly()) return@get
            call.respond(service.buildings())
        }

        // Сеть коридоров этажа для режима разбора маршрута в webapp.
        // Наружу отдаётся то же, что уже видно в плане этажа, — новых
        // данных не раскрывает.
        get("/graph") {
            if (!call.webOnly()) return@get
            val building = call.request.queryParameters["building"].orEmpty()
            val floor = call.request.queryParameters["floor"]?.toIntOrNull()
            if (building.isBlank() || floor == null) {
                call.respond(HttpStatusCode.BadRequest, RouteError("invalid_floor", input = building))
                return@get
            }
            val floorGraph = service.floorGraph(building, floor)
            if (floorGraph == null) {
                call.respond(HttpStatusCode.NotFound, RouteError("unknown_building", input = building))
                return@get
            }
            call.respond(floorGraph)
        }

        // ?room=403л&room=акт.з. → те из них, что есть на схемах.
        get("/known") {
            if (!call.webOnly()) return@get
            val rooms = call.request.queryParameters.getAll("room").orEmpty()
                .map { it.take(QR_PARAM_MAX_LENGTH) }.distinct().take(KNOWN_ROOMS_MAX)
            call.respond(service.knownRooms(rooms))
        }

        // Карточка кабинета: имя, этаж и кафедры в нём (из rooms-info.json).
        get("/room") {
            if (!call.webOnly()) return@get
            val id = call.request.queryParameters["id"].orEmpty().take(QR_PARAM_MAX_LENGTH)
            val info = service.roomInfo(id)
            if (info == null) {
                call.respond(HttpStatusCode.NotFound, RouteError("invalid_room", input = id))
                return@get
            }
            call.respond(info)
        }

        // Полезные точки всех корпусов — значки на планах. Их десятки, отдаём разом.
        get("/pois") {
            if (!call.webOnly()) return@get
            call.respond(service.pois())
        }

        get("/search") {
            if (!call.webOnly()) return@get
            val q = call.request.queryParameters["q"].orEmpty()
            val limit = call.request.queryParameters["limit"]?.toIntOrNull()
                ?.coerceIn(1, SEARCH_LIMIT_MAX)
                ?: SEARCH_LIMIT_DEFAULT
            // Расписание людей нужно только поиску по фамилии: не для id точки (тап по плану, «ближайший …»)
            // и не дольше пары секунд, если МАДИ отвечает медленно.
            val people = if (q.count { it.isLetter() } >= 3 && !q.trim().startsWith(NEAREST_PREFIX) && service.graph.node(q.trim()) == null) {
                // Загрузка идёт сама по себе: прерванная не попала бы в кэш, и следующий поиск ждал бы снова.
                val loading = call.application.async { schedulePeople() }
                withTimeoutOrNull(PEOPLE_TIMEOUT) { loading.await() }.orEmpty()
            } else {
                emptyList()
            }
            call.respond(service.search(q, limit, call.request.queryParameters["from"], people))
        }

        rateLimit(RateLimitName("nav-route")) {
            get("/route") {
                if (!call.webOnly()) return@get
                // На символ длиннее предела: такой ввод в лог не попадёт, а обрезок почты попал бы.
                val from = call.request.queryParameters["from"]?.take(MAX_TYPED + 1)
                val to = call.request.queryParameters["to"]?.take(MAX_TYPED + 1)
                val accessible = call.request.queryParameters["accessible"].toBoolean()
                if (from.isNullOrBlank() || to.isNullOrBlank()) {
                    call.respond(
                        HttpStatusCode.BadRequest,
                        RouteError("invalid_room", unresolved = if (from.isNullOrBlank()) "from" else "to"),
                    )
                    return@get
                }
                call.respondNavigation(service.route(from, to, accessible, log = call.request.queryParameters["stats"] == "1"))
            }
        }

        get("/qr") {
            if (!call.webOnly()) return@get
            val from = call.request.queryParameters["from"]?.trim()
            val to = call.request.queryParameters["to"]?.trim()
            if (from.isNullOrBlank() || to.isNullOrBlank() ||
                from.length > QR_PARAM_MAX_LENGTH || to.length > QR_PARAM_MAX_LENGTH
            ) {
                call.respond(
                    HttpStatusCode.BadRequest,
                    RouteError(
                        "invalid_room",
                        unresolved = if (from.isNullOrBlank() || from.length > QR_PARAM_MAX_LENGTH) "from" else "to",
                    ),
                )
                return@get
            }

            val svg = QrSvgRenderer.render(
                QrEncoder.encode(navShareUrl(publicBaseUrl, from, to)),
                logoDataUri = QrLogo.dataUri,
            )
            // Чистая функция от (from, to, имени сайта) — кэшировать можно смело.
            call.response.header(HttpHeaders.CacheControl, "public, max-age=604800, immutable")
            call.respondText(svg, ContentType.Image.SVG)
        }
    }
}

private suspend fun io.ktor.server.application.ApplicationCall.respondNavigation(out: RouteOutcome) {
    when (out) {
        is RouteOutcome.Success -> respond(out.response)
        is RouteOutcome.InvalidRoom -> respond(HttpStatusCode.BadRequest,
            RouteError("invalid_room", unresolved = out.unresolved, input = out.input))
        RouteOutcome.NoPath -> respond(HttpStatusCode.NotFound, RouteError("no_path"))
        RouteOutcome.RoomClosed -> respond(HttpStatusCode.NotFound, RouteError("room_closed"))
    }
}

/**
 * Ссылка, которая зашивается в QR. Собирается **на сервере** из `from`/`to`, а не принимается
 * готовой: иначе эндпоинт стал бы открытым QR-прокси, штампующим коды на чужие URL с нашего домена.
 * Точки уходят только в токен короткой ссылки нашего же origin (`/link/nav/…`).
 *
 * Метка `nav-qr` в токене отличает переходы по отсканированному коду от переходов по
 * скопированной ссылке (`nav-share`, см. `webapp/js/qr-sheet.js`).
 */
internal fun navShareUrl(baseUrl: String, from: String, to: String): String =
    ShareLink.Route(from, to, ref = "nav-qr").url(baseUrl)
