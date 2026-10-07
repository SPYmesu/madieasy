package su.spyme.madieasy.server.navigation

import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.encodeURLParameter
import io.ktor.server.application.Application
import io.ktor.server.application.install
import io.ktor.server.plugins.ratelimit.RateLimit
import io.ktor.server.plugins.ratelimit.RateLimitName
import io.ktor.server.plugins.ratelimit.rateLimit
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.route
import su.spyme.madieasy.data.export.QrEncoder
import su.spyme.madieasy.data.export.QrSvgRenderer
import su.spyme.madieasy.server.navigation.model.RouteError
import kotlin.time.Duration.Companion.minutes

private const val SEARCH_LIMIT_DEFAULT = 10
private const val SEARCH_LIMIT_MAX = 50

/** Столько кабинетов проверяет один запрос /known — с запасом на неделю расписания. */
private const val KNOWN_ROOMS_MAX = 100

/**
 * Ограничение длины `from`/`to` для QR. Держит версию кода в разумных рамках (при 64 символах
 * кириллицы в каждом параметре — не больше 32-й версии) и заодно режет абьюз эндпоинта.
 */
private const val QR_PARAM_MAX_LENGTH = 64

/**
 * Регистрирует лимитер "nav-route" (60 запросов в минуту на IP) внутри
 * единого install(RateLimit) — Ktor допускает только одну установку
 * плагина, и этот метод вызывается из общего блока в `module()`.
 */
fun io.ktor.server.plugins.ratelimit.RateLimitConfig.registerNavRouteLimiter() {
    register(RateLimitName("nav-route")) {
        rateLimiter(limit = 60, refillPeriod = 1.minutes)
        requestKey { call ->
            call.request.headers["X-Forwarded-For"]?.substringBefore(',')?.trim()
                ?: call.request.local.remoteHost
        }
    }
}

/**
 * Старый интерфейс, оставлен для тестов, которым достаточно одного
 * лимитера. В проде вместо него работает [registerNavRouteLimiter] из
 * общего блока install(RateLimit).
 */
fun Application.configureNavigationRateLimit() {
    install(RateLimit) { registerNavRouteLimiter() }
}

/**
 * @param publicBaseUrl origin, который зашивается в QR-код (`WEBAPP_URL`). Дефолт нужен тестам,
 *   которым сам origin не важен.
 */
fun Route.navigationRoutes(
    service: NavigationService,
    publicBaseUrl: String = "https://madieasy.spyme.su",
) {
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

        get("/search") {
            if (!call.webOnly()) return@get
            val q = call.request.queryParameters["q"].orEmpty()
            val limit = call.request.queryParameters["limit"]?.toIntOrNull()
                ?.coerceIn(1, SEARCH_LIMIT_MAX)
                ?: SEARCH_LIMIT_DEFAULT
            call.respond(service.search(q, limit))
        }

        rateLimit(RateLimitName("nav-route")) {
            get("/route") {
                if (!call.webOnly()) return@get
                val from = call.request.queryParameters["from"]
                val to = call.request.queryParameters["to"]
                val accessible = call.request.queryParameters["accessible"].toBoolean()
                if (from.isNullOrBlank() || to.isNullOrBlank()) {
                    call.respond(
                        HttpStatusCode.BadRequest,
                        RouteError("invalid_room", unresolved = if (from.isNullOrBlank()) "from" else "to"),
                    )
                    return@get
                }
                when (val out = service.route(from, to, accessible)) {
                    is RouteOutcome.Success -> call.respond(out.response)
                    is RouteOutcome.InvalidRoom -> call.respond(
                        HttpStatusCode.BadRequest,
                        RouteError("invalid_room", unresolved = out.unresolved, input = out.input),
                    )
                    is RouteOutcome.PatternMissing -> call.respond(
                        HttpStatusCode.BadRequest,
                        RouteError("invalid_room", unresolved = out.unresolved, input = out.input),
                    )
                    RouteOutcome.NoPath -> call.respond(
                        HttpStatusCode.NotFound,
                        RouteError("no_path"),
                    )
                }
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
                    RouteError("invalid_room", unresolved = if (from.isNullOrBlank()) "from" else "to"),
                )
                return@get
            }

            val svg = QrSvgRenderer.render(
                QrEncoder.encode(navShareUrl(publicBaseUrl, from, to)),
                logoDataUri = QrLogo.dataUri,
            )
            // Чистая функция от (from, to, WEBAPP_URL) — кэшировать можно смело.
            call.response.header(HttpHeaders.CacheControl, "public, max-age=604800, immutable")
            call.respondText(svg, ContentType.Image.SVG)
        }
    }
}

/**
 * Ссылка, которая зашивается в QR. Собирается **на сервере** из `from`/`to`, а не принимается
 * готовой: иначе эндпоинт стал бы открытым QR-прокси, штампующим коды на чужие URL с нашего домена.
 * Параметры уходят только в percent-encoded query нашего же origin.
 *
 * `ref=nav-qr` отличает переходы по отсканированному коду от переходов по скопированной ссылке
 * (`ref=nav-share`, см. `webapp/js/screens/navigation.js`).
 */
internal fun navShareUrl(baseUrl: String, from: String, to: String): String = buildString {
    append(baseUrl.trimEnd('/'))
    append("/?from=")
    append(from.encodeURLParameter())
    append("&to=")
    append(to.encodeURLParameter())
    append("&ref=nav-qr")
}
