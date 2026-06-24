package su.spyme.madieasy.server.news

import io.ktor.http.HttpStatusCode
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.route

fun Route.newsRoutes(service: NewsService) {
    route("/api/news") {
        get {
            call.respond(service.list())
        }
        get("/{slug}") {
            val slug = call.parameters["slug"].orEmpty()
            val article = service.article(slug)
                ?: return@get call.respond(HttpStatusCode.NotFound, mapOf("error" to "not_found"))
            call.respond(article)
        }
    }
}
