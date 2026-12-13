package su.spyme.madieasy.server.kb

import io.ktor.client.HttpClient
import io.ktor.http.HttpStatusCode
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.route
import su.spyme.madieasy.server.materials.forwardTo

/**
 * База знаний. Экземпляр без `kb.jsonl` пересылает запросы туда же, куда материалы.
 *
 *  - `GET /api/kb/search?q=&category=&exclude=` — поиск; пустой `q` — категория или свежие;
 *  - `GET /api/kb/categories` — категории с числом вопросов;
 *  - `GET /api/kb/{id}` — один вопрос (прямая ссылка).
 */
fun Route.knowledgeRoutes(service: KnowledgeService, upstream: String?, client: HttpClient) {
    if (!service.available) {
        if (upstream != null) get("/api/kb/{...}") { call.forwardTo(upstream, client) }
        return
    }
    route("/api/kb") {
        get("/search") {
            val p = call.request.queryParameters
            call.respond(service.search(p["q"].orEmpty().take(300), p["category"], exclude = p["exclude"]?.toIntOrNull()))
        }
        get("/categories") { call.respond(service.categories()) }
        get("/{id}") {
            val entry = call.parameters["id"]?.toIntOrNull()?.let(service::entry)
                ?: return@get call.respond(HttpStatusCode.NotFound)
            call.respond(entry)
        }
    }
}
