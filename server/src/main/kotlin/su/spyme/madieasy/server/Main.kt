package su.spyme.madieasy.server

import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import io.ktor.server.application.Application
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry
import kotlinx.coroutines.runBlocking
import org.slf4j.LoggerFactory
import su.spyme.madieasy.data.network.MadiApi
import su.spyme.madieasy.server.bot.TelegramBot
import su.spyme.madieasy.server.cache.CacheService
import io.ktor.server.application.install
import io.ktor.server.plugins.ratelimit.RateLimit
import su.spyme.madieasy.server.navigation.NavigationService
import su.spyme.madieasy.server.news.NewsService
import su.spyme.madieasy.server.notifications.NotificationService
import su.spyme.madieasy.server.notifications.NotificationStore
import io.ktor.client.HttpClient
import su.spyme.madieasy.server.ratings.RatingsService
import java.io.File
import su.spyme.madieasy.server.plugins.buildMeterRegistry
import su.spyme.madieasy.server.plugins.configureCommon
import su.spyme.madieasy.server.plugins.configureCors
import su.spyme.madieasy.server.plugins.configureMetrics
import su.spyme.madieasy.server.plugins.configureRouting
import su.spyme.madieasy.server.plugins.configureSerialization
import su.spyme.madieasy.server.plugins.configureStatusPages
import su.spyme.madieasy.server.plugins.perIp
import su.spyme.madieasy.server.service.HttpClientFactory
import su.spyme.madieasy.server.service.MadiService
import su.spyme.madieasy.server.service.RoomIndex

private val log = LoggerFactory.getLogger("Main")

fun main() {
    val config = ServerConfig.fromEnv()
    log.info("Стартую MadiEasy на ${config.host}:${config.port}")
    log.info("Папка webapp: ${config.webappDir.absolutePath} (есть=${config.webappDir.isDirectory})")
    log.info("BOT_TOKEN: ${if (config.botToken == null) "не задан" else "задан"}")
    log.info("WEBAPP_URL: ${config.webappUrl}")

    val registry = buildMeterRegistry()
    val httpClient = HttpClientFactory.create()
    val cache = CacheService(registry)
    val madiApi = MadiApi(httpClient)
    val service = MadiService(madiApi, cache, registry)

    val navigation = config.navDataDir?.let { dir ->
        runCatching { NavigationService.fromDirectory(dir) }
            .onFailure { log.warn("Не загрузил данные навигации из $dir: ${it.message}") }
            .getOrNull()
    }
    log.info("Indoor-навигация: ${if (navigation != null) "загружена" else "выключена (NAV_DATA_DIR не задан)"}")

    val news = NewsService(config.newsDir)
    log.info("Новости: каталог ${config.newsDir.absolutePath} (есть=${config.newsDir.isDirectory})")

    val ratings = RatingsService(httpClient, config.lokiUrl, config.ratingsUpstream, File(config.newsDir, "donors.txt"))
    log.info("Рейтинги: ${config.lokiUrl?.let { "Loki $it" } ?: config.ratingsUpstream?.let { "у $it" } ?: "выключены"}")

    // Настройки уведомлений живут рядом с ботом; копии пересылают их туда.
    val notifications = if (config.databaseUrl != null && config.botToken != null) {
        NotificationStore(config.databaseUrl, config.databaseUser, config.databasePassword).takeIf { store ->
            runCatching { store.migrate() }
                .onFailure { log.warn("Postgres уведомлений недоступен: ${it.message}") }
                .isSuccess
        }
    } else null
    log.info("Уведомления: ${if (notifications != null) "Postgres" else config.notificationsUpstream?.let { "пересылка на $it" } ?: "выключены"}")

    val bot = config.botToken?.let { token ->
        val telegramBot = TelegramBot(
            client = httpClient,
            token = token,
            webappUrl = config.webappUrl,
            registry = registry,
        )
        runBlocking {
            val username = telegramBot.resolveUsername()
            log.info("Username бота: ${username ?: "неизвестен"}")
            val webhookUrl = config.webhookBaseUrl.trimEnd('/') + config.webhookPath
            val ok = telegramBot.setWebhook(webhookUrl)
            log.info("Регистрация webhook: ${if (ok) "ok" else "FAILED"} → $webhookUrl")
        }
        telegramBot
    }

    embeddedServer(Netty, port = config.port, host = config.host) {
        module(config, service, navigation, news, ratings, bot, registry, notifications, httpClient)
    }.start(wait = true)
}

fun Application.module(
    config: ServerConfig,
    service: MadiService,
    navigation: NavigationService?,
    news: NewsService,
    ratings: RatingsService,
    bot: TelegramBot?,
    registry: PrometheusMeterRegistry,
    notifications: NotificationStore?,
    httpClient: HttpClient,
) {
    configureCommon()
    configureMetrics(registry)
    // Все имена лимитеров регистрируем одним install — Ktor допускает
    // ровно одну установку плагина RateLimit на приложение.
    install(RateLimit) {
        perIp("app-events")
        if (navigation != null) perIp("nav-route")
    }
    configureSerialization()
    configureCors()
    configureStatusPages()
    // Занятость аудиторий собирает каждый экземпляр: индекс живёт в памяти,
    // а студентов из России вход в Тольятти приводит и на экземпляр с ботом.
    val rooms = RoomIndex(service, config.stateDir?.let { File(it, "rooms.json.gz") })
    rooms.start(this)
    configureRouting(config, service, navigation, news, ratings, bot, registry, rooms, notifications, httpClient)
    if (notifications != null && bot != null) NotificationService(notifications, service, bot, registry).start(this)
}
