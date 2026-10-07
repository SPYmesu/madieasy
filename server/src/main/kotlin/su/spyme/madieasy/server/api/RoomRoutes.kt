package su.spyme.madieasy.server.api

import io.ktor.http.HttpStatusCode
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import su.spyme.madieasy.server.service.RoomIndex

private const val ROOMS_LIMIT_DEFAULT = 30
private const val ROOMS_LIMIT_MAX = 100

fun Route.roomRoutes(index: RoomIndex) {
    // Поиск аудитории по всему МАДИ: ?q=617 → кабинеты с занятостью на неделю.
    get("/api/rooms/search") {
        val q = call.request.queryParameters["q"].orEmpty().take(64)
        val limit = call.request.queryParameters["limit"]?.toIntOrNull()
            ?.coerceIn(1, ROOMS_LIMIT_MAX) ?: ROOMS_LIMIT_DEFAULT
        val found = index.search(q, limit)
        if (found == null) {
            call.respond(HttpStatusCode.ServiceUnavailable, mapOf("code" to "rooms_not_ready"))
        } else {
            call.respond(found)
        }
    }
}
