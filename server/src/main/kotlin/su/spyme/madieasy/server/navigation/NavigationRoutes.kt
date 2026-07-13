package su.spyme.madieasy.server.navigation

import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.application.install
import io.ktor.server.plugins.ratelimit.RateLimit
import io.ktor.server.plugins.ratelimit.RateLimitName
import io.ktor.server.plugins.ratelimit.rateLimit
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.route
import su.spyme.madieasy.server.navigation.model.RouteError
import kotlin.time.Duration.Companion.minutes

private const val SEARCH_LIMIT_DEFAULT = 10
private const val SEARCH_LIMIT_MAX = 50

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

fun Route.navigationRoutes(service: NavigationService) {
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
    }
}
