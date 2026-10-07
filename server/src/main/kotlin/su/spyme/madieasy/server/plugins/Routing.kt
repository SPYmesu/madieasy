package su.spyme.madieasy.server.plugins

import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.request.receiveText
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry
import org.slf4j.LoggerFactory
import su.spyme.madieasy.server.ServerConfig
import su.spyme.madieasy.server.api.calendarRoutes
import su.spyme.madieasy.server.api.curriculumRoutes
import su.spyme.madieasy.server.api.eventsRoutes
import su.spyme.madieasy.server.api.roomRoutes
import su.spyme.madieasy.server.api.scheduleRoutes
import su.spyme.madieasy.server.service.RoomIndex
import su.spyme.madieasy.server.api.teacherRoutes
import su.spyme.madieasy.server.bot.botRoutes
import su.spyme.madieasy.server.bot.TelegramBot
import su.spyme.madieasy.server.navigation.NavigationService
import su.spyme.madieasy.server.navigation.navigationRoutes
import su.spyme.madieasy.server.news.NewsService
import su.spyme.madieasy.server.news.newsRoutes
import su.spyme.madieasy.server.service.MadiService
import su.spyme.madieasy.server.webapp.webappRoutes

fun Application.configureRouting(
    config: ServerConfig,
    service: MadiService,
    navigation: NavigationService?,
    news: NewsService,
    bot: TelegramBot?,
    registry: PrometheusMeterRegistry,
    rooms: RoomIndex,
) {
    val debugLog = LoggerFactory.getLogger("WebAppDebug")
    routing {
        // Healthcheck для docker и uptime-мониторингов.
        get("/health") {
            call.respond(mapOf("status" to "ok"))
        }

        // Эндпоинт для Prometheus scrape. Закрыт METRICS_TOKEN — на хосте
        // proxy виртхост публичный, в открытый интернет /metrics торчать
        // не должно. Токен можно передать тремя способами (по приоритету):
        //   - Authorization: Bearer <token>  (как делает сам Prometheus)
        //   - X-Metrics-Token: <token>       (для ручных тулзов)
        //   - ?token=<token>                 (удобно для curl)
        get("/metrics") {
            val expected = config.metricsToken
            if (expected.isNullOrBlank()) {
                call.respond(HttpStatusCode.ServiceUnavailable, "metrics disabled")
                return@get
            }
            val authHeader = call.request.headers["Authorization"]
            val bearerToken = authHeader?.removePrefix("Bearer ")?.takeIf { it != authHeader }
            val provided = bearerToken
                ?: call.request.headers["X-Metrics-Token"]
                ?: call.request.queryParameters["token"]
            if (provided != expected) {
                // Считаем неудачные попытки доступа — по ним хорошо видно
                // сканеры, которые ломятся на /metrics. reason=missing
                // отличает «не пытался» от «пытался не с тем токеном».
                val reason = if (provided.isNullOrBlank()) "missing" else "wrong"
                registry.counter("metrics_auth_failed_total", "reason", reason).increment()
                call.respond(HttpStatusCode.Unauthorized)
                return@get
            }
            call.respondText(
                text = registry.scrape(),
                contentType = ContentType.parse("text/plain; version=0.0.4; charset=utf-8"),
            )
        }

        // Сюда WebApp шлёт логи своей плавающей debug-панели, чтобы их
        // можно было прочитать из docker logs.
        post("/api/_debug") {
            val text = call.receiveText()
            debugLog.info("\n----- лог webapp клиента -----\n{}\n----- конец лога -----", text)
            call.respond(mapOf("ok" to true))
        }

        // REST API
        scheduleRoutes(service)
        roomRoutes(rooms)
        calendarRoutes(service)
        curriculumRoutes(service)
        teacherRoutes(service)
        eventsRoutes(registry, service)
        navigation?.let { navigationRoutes(it, config.webappUrl) }
        newsRoutes(news)

        // Webhook телеграм-бота — поднимаем только если задан BOT_TOKEN.
        if (bot != null) {
            botRoutes(config, bot, service, registry)
        }

        // Статика WebApp. ОБЯЗАТЕЛЬНО последней — иначе её SPA-фоллбэк
        // перехватит /api/* раньше, чем сработают REST-роуты выше.
        webappRoutes(config.webappDir)
    }
}
