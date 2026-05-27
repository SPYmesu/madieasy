package su.spyme.madieasy.server.plugins

import io.ktor.server.application.Application
import io.ktor.server.request.receiveText
import io.ktor.server.response.respond
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import org.slf4j.LoggerFactory
import su.spyme.madieasy.server.ServerConfig
import su.spyme.madieasy.server.api.calendarRoutes
import su.spyme.madieasy.server.api.curriculumRoutes
import su.spyme.madieasy.server.api.scheduleRoutes
import su.spyme.madieasy.server.api.teacherRoutes
import su.spyme.madieasy.server.api.zaochRoutes
import su.spyme.madieasy.server.bot.botRoutes
import su.spyme.madieasy.server.bot.TelegramBot
import su.spyme.madieasy.server.service.MadiService
import su.spyme.madieasy.server.webapp.webappRoutes

fun Application.configureRouting(
    config: ServerConfig,
    service: MadiService,
    bot: TelegramBot?,
) {
    val debugLog = LoggerFactory.getLogger("WebAppDebug")
    routing {
        // Health
        get("/health") {
            call.respond(mapOf("status" to "ok"))
        }

        // Client-side debug log uploader. The webapp's floating debug panel
        // POSTs its text content here so we can read it from docker logs.
        post("/api/_debug") {
            val text = call.receiveText()
            debugLog.info("\n----- webapp client log -----\n{}\n----- end client log -----", text)
            call.respond(mapOf("ok" to true))
        }

        // API
        scheduleRoutes(service)
        calendarRoutes(service)
        curriculumRoutes(service)
        teacherRoutes(service)
        zaochRoutes(service)

        // Bot webhook
        if (bot != null) {
            botRoutes(config, bot, service)
        }

        // Static webapp (MUST be last so /api/* wins over SPA fallback)
        webappRoutes(config)
    }
}
