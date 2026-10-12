package su.spyme.madieasy.server.ratings

import io.ktor.http.HttpStatusCode
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get

fun Route.ratingsRoutes(service: RatingsService) {
    get("/api/ratings") {
        val days = call.request.queryParameters["days"]?.toIntOrNull() ?: 30
        if (days !in RATING_DAYS) {
            return@get call.respond(HttpStatusCode.BadRequest, mapOf("error" to "days"))
        }
        call.respond(service.ratings(days))
    }
}
