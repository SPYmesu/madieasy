package su.spyme.madieasy.server.plugins

import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.plugins.ratelimit.RateLimitName
import io.ktor.server.plugins.ratelimit.rateLimit
import io.ktor.server.request.receiveText
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import io.ktor.client.HttpClient
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.datetime.Clock
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import su.spyme.madieasy.data.model.WeekType
import su.spyme.madieasy.data.model.weekTypeForDate
import org.slf4j.LoggerFactory
import java.io.File
import java.security.MessageDigest
import su.spyme.madieasy.server.ServerConfig
import su.spyme.madieasy.server.api.calendarRoutes
import su.spyme.madieasy.server.api.curriculumRoutes
import su.spyme.madieasy.server.api.eventsRoutes
import su.spyme.madieasy.server.api.roomRoutes
import su.spyme.madieasy.server.api.scheduleRoutes
import su.spyme.madieasy.server.service.RoomIndex
import su.spyme.madieasy.server.api.teacherRoutes
import su.spyme.madieasy.server.assistant.Assistant
import su.spyme.madieasy.server.assistant.Embedder
import su.spyme.madieasy.server.assistant.Weather
import su.spyme.madieasy.server.bot.AssistantChat
import su.spyme.madieasy.server.bot.GroupSchedules
import su.spyme.madieasy.server.bot.botRoutes
import su.spyme.madieasy.server.bot.maxRoutes
import su.spyme.madieasy.server.bot.MaxBot
import su.spyme.madieasy.server.bot.TelegramBot
import su.spyme.madieasy.server.kb.KnowledgeService
import su.spyme.madieasy.server.kb.knowledgeRoutes
import su.spyme.madieasy.server.materials.MaterialsService
import su.spyme.madieasy.server.materials.materialsRoutes
import su.spyme.madieasy.server.navigation.NavigationService
import su.spyme.madieasy.server.notifications.NotificationStore
import su.spyme.madieasy.server.notifications.notificationRoutes
import su.spyme.madieasy.server.navigation.navigationRoutes
import su.spyme.madieasy.server.navigation.schedulePeople
import su.spyme.madieasy.server.news.NewsService
import su.spyme.madieasy.server.news.newsRoutes
import su.spyme.madieasy.server.ratings.RatingsService
import su.spyme.madieasy.server.ratings.ratingsRoutes
import su.spyme.madieasy.server.notifications.INIT_DATA_HEADER
import su.spyme.madieasy.server.notifications.MAX_INIT_DATA_HEADER
import su.spyme.madieasy.server.rollcall.BotCommands
import su.spyme.madieasy.server.rollcall.ChatBot
import su.spyme.madieasy.server.rollcall.MaxChat
import su.spyme.madieasy.server.rollcall.RollcallBackend
import su.spyme.madieasy.server.rollcall.TelegramChat
import su.spyme.madieasy.server.rollcall.RollcallService
import su.spyme.madieasy.server.rollcall.RollcallStore
import su.spyme.madieasy.server.rollcall.rollcallRoutes
import su.spyme.madieasy.server.service.MadiService
import su.spyme.madieasy.server.webapp.SITE_URL
import su.spyme.madieasy.server.webapp.schedulePagePaths
import su.spyme.madieasy.server.webapp.schedulePages
import su.spyme.madieasy.server.webapp.sharePreview
import su.spyme.madieasy.server.webapp.shareLinkRoutes
import su.spyme.madieasy.server.webapp.webappRoutes
import su.spyme.madieasy.server.webapp.zaochPages

private const val DEBUG_LOG_MAX_CHARS = 16 * 1024
private const val CSP_REPORT_MAX_CHARS = 4 * 1024

fun Application.configureRouting(
    config: ServerConfig,
    service: MadiService,
    navigation: NavigationService?,
    news: NewsService,
    ratings: RatingsService,
    bot: TelegramBot?,
    registry: PrometheusMeterRegistry,
    rooms: RoomIndex,
    notifications: NotificationStore?,
    httpClient: HttpClient,
    materials: MaterialsService = MaterialsService(null),
    knowledge: KnowledgeService = KnowledgeService(null),
    rollcalls: RollcallStore? = null,
    maxBot: MaxBot? = null,
    embedder: Embedder? = null,
) {
    val debugLog = LoggerFactory.getLogger("WebAppDebug")
    val cspLog = LoggerFactory.getLogger("CspReport")
    routing {
        // Healthcheck для docker и uptime-мониторингов.
        get("/health") {
            call.respond(mapOf("status" to "ok"))
        }

        // Эндпоинт для Prometheus scrape. Закрыт METRICS_TOKEN: в открытый
        // интернет /metrics торчать не должно. Токен приходит как `Authorization: Bearer <token>` –
        // так его шлёт Prometheus.
        get("/metrics") {
            val expected = config.metricsToken
            if (expected.isNullOrBlank()) {
                call.respond(HttpStatusCode.ServiceUnavailable, "metrics disabled")
                return@get
            }
            if (config.metricsAllow.isNotEmpty() && !addressAllowed(call.clientAddress(), config.metricsAllow)) {
                registry.counter("metrics_auth_failed_total", "reason", "address").increment()
                call.respond(HttpStatusCode.Forbidden)
                return@get
            }
            val authHeader = call.request.headers["Authorization"]
            val provided = authHeader?.removePrefix("Bearer ")?.takeIf { it != authHeader }
            val matches = provided != null &&
                MessageDigest.isEqual(provided.toByteArray(), expected.toByteArray())
            if (!matches) {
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
        // можно было прочитать из docker logs. Эндпоинт открытый, поэтому лимитер
        // событий и обрезка: иначе любой забивал бы логи и Loki мегабайтами.
        rateLimit(RateLimitName("app-events")) {
            post("/api/_debug") {
                val text = call.receiveText().take(DEBUG_LOG_MAX_CHARS)
                debugLog.info("\n----- лог webapp клиента -----\n{}\n----- конец лога -----", text)
                call.respond(mapOf("ok" to true))
            }
        }
        // Отчёты о нарушениях CSP (см. configureCommon): браузер шлёт их сам, по
        // штуке на нарушение — свой лимитер, чтобы не съедать квоту событий.
        rateLimit(RateLimitName("csp")) {
            post("/api/_csp") {
                cspLog.info("{}", call.receiveText().take(CSP_REPORT_MAX_CHARS))
                call.respond(HttpStatusCode.NoContent)
            }
        }

        // REST API
        scheduleRoutes(service, rooms)
        roomRoutes(rooms)
        calendarRoutes(service)
        curriculumRoutes(service)
        teacherRoutes(service, rooms)
        val zaochDir = File(config.webappDir, "assets/generated/zaoch")
        val zaoch = { zaochPages(zaochDir, Clock.System.now().toLocalDateTime(TimeZone.of("Europe/Moscow")).date) }
        eventsRoutes(registry, service) { zaoch().groups.keys }
        // QR ведёт на основное имя сайта, а не на адрес мини-приложения: у каждого
        // домена своё хранилище, и человек на втором считался бы вторым.
        navigation?.let {
            navigationRoutes(it, SITE_URL) {
                val today = Clock.System.now().toLocalDateTime(TimeZone.of("Europe/Moscow"))
                // Сбой МАДИ не должен гасить остальное: неделя по календарю, без преподавателей – пусто.
                val current = orDefault(WeekType.UNKNOWN) { service.getWeekType() }
                val calendar = orDefault(emptyList()) { service.getWeekCalendar() }
                val week = weekTypeForDate(today.date, today.date, current, calendar)
                schedulePeople(orDefault(emptyList()) { service.getTeachers() }, rooms.snapshot, week, today)
            }
        }
        newsRoutes(news)
        ratingsRoutes(ratings)
        val groupDays = GroupSchedules(service, snapshot = { rooms.snapshot }, zaoch = zaoch)
        // Без бота и базы запросы перекличек пересылаются на `NOTIFICATIONS_UPSTREAM`.
        fun commandsOf(chat: ChatBot, store: RollcallStore): BotCommands {
            val commands = BotCommands(RollcallService(store, chat, groupDays, this@configureRouting), chat, groupDays)
            commands.service.startTicking()
            this@configureRouting.launch { commands.publish() }
            return commands
        }
        val telegramCommands = if (rollcalls != null && bot != null) commandsOf(TelegramChat(bot), rollcalls) else null
        val maxCommands = if (rollcalls != null && maxBot != null) commandsOf(MaxChat(maxBot), rollcalls.on("max")) else null
        rollcallRoutes(
            listOfNotNull(
                telegramCommands?.let { RollcallBackend(INIT_DATA_HEADER, config.botToken!!, it.service) },
                maxCommands?.let { RollcallBackend(MAX_INIT_DATA_HEADER, config.maxBotToken!!, it.service) },
            ),
            groupDays, config.notificationsUpstream, httpClient,
        )
        notificationRoutes(notifications, config.botToken, config.notificationsUpstream, httpClient)
        materialsRoutes(materials, config.materialsUpstream, httpClient)
        knowledgeRoutes(knowledge, config.materialsUpstream, httpClient)

        // Публичные страницы групп и преподавателей — из ночного снимка расписаний,
        // заочные группы — из статики скрапера.
        val snapshot = { rooms.snapshot }
        schedulePages(snapshot, service::getTeachers, zaoch)

        // Webhook телеграм-бота — поднимаем только если задан BOT_TOKEN.
        if (bot != null) {
            val assistant = Assistant(groupDays, service, knowledge, Weather(httpClient), registry, embedder, snapshot)
            val chat = AssistantChat(
                assistant, bot,
                // Без базы группу не вспомнить – бот попросит назвать её в вопросе.
                { id -> checkNotNull(telegramCommands).service.io { userGroup(id) } },
                { id -> checkNotNull(telegramCommands).service.io { chat(id) }?.settings?.group },
            )
            botRoutes(config, bot, service, registry, zaoch, telegramCommands, chat)
        }
        maxRoutes(maxBot, service, registry, config.notificationsUpstream, httpClient, maxCommands, zaoch)

        // Короткие ссылки «Поделиться» – главная webapp с превью под ссылку.
        shareLinkRoutes(config.webappDir) { sharePreview(it, service::getTeachers, zaochDir, navigation, knowledge) }

        // Статика WebApp, robots.txt и sitemap.xml со страницами выше.
        webappRoutes(config.webappDir) { schedulePagePaths(snapshot, service::getTeachers, zaoch) }
    }
}

/** Как runCatching, но отмена (таймаут поиска людей) не глотается. */
private suspend fun <T> orDefault(default: T, block: suspend () -> T): T =
    try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        default
    }
