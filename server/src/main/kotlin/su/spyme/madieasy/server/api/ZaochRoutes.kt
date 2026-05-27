package su.spyme.madieasy.server.api

import io.ktor.http.HttpStatusCode
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.route
import su.spyme.madieasy.server.service.MadiService

fun Route.zaochRoutes(service: MadiService) {
    route("/api/zaoch/{taskId}") {
        get {
            val taskId = call.parameters["taskId"]?.toIntOrNull()
                ?: throw IllegalArgumentException("taskId должен быть числом")
            val url = service.getZaochUrl(taskId)
                ?: return@get call.respond(HttpStatusCode.NotFound, mapOf("url" to null))
            call.respond(mapOf("url" to url))
        }
    }
}
