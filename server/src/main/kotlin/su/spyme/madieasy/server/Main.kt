package su.spyme.madieasy.server

import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import io.ktor.server.application.Application
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlin.system.exitProcess
import kotlin.time.Duration.Companion.minutes
import org.slf4j.LoggerFactory
import su.spyme.madieasy.data.network.MadiApi
import su.spyme.madieasy.server.bot.MAX_WEBHOOK_PATH
import su.spyme.madieasy.server.bot.MaxBot
import su.spyme.madieasy.server.assistant.Embedder
import su.spyme.madieasy.server.assistant.OnnxEmbedder
import su.spyme.madieasy.server.bot.OWNER_NONE
import su.spyme.madieasy.server.bot.TelegramBot
import su.spyme.madieasy.server.bot.asCopyOf
import su.spyme.madieasy.server.bot.ownedHere
import su.spyme.madieasy.server.bot.owner
import su.spyme.madieasy.server.bot.roleChanged
import su.spyme.madieasy.server.cache.CacheService
import su.spyme.madieasy.server.kb.KnowledgeService
import su.spyme.madieasy.server.materials.MaterialsService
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
import su.spyme.madieasy.server.rollcall.RollcallStore
import su.spyme.madieasy.server.service.HttpClientFactory
import su.spyme.madieasy.server.service.MadiService
import su.spyme.madieasy.server.service.RoomIndex

private val log = LoggerFactory.getLogger("Main")

/** После перезагрузки хоста Postgres поднимается позже сервера: без повтора функция осталась бы выключенной до рестарта. */
private fun migrated(what: String, migrate: () -> Unit): Boolean {
    repeat(10) { attempt ->
        if (attempt > 0) Thread.sleep(2_000)
        runCatching(migrate).onSuccess { return true }.onFailure { log.warn("Postgres $what недоступен: ${it.message}") }
    }
    return false
}

fun main() {
    val env = ServerConfig.fromEnv()
    val registry = buildMeterRegistry()
    val httpClient = HttpClientFactory.create()
    // Бота поднимаем, только когда Telegram подтвердил, что он наш: второй экземпляр
    // слал бы всё дважды и со своей базой. Роль сменилась – перезапуск в новой.
    val guard = env.botToken?.takeIf { env.webhookGuard }?.let { TelegramBot(httpClient, it, env.webappUrl, registry) }
    val owner = if (guard == null) OWNER_NONE else runBlocking { guard.owner(env.webhookBaseUrl) }
    val config = if (ownedHere(owner)) env else env.asCopyOf(owner)
    if (!ownedHere(owner)) log.warn(if (owner == null) "Telegram не ответил, чей бот: пока без Telegram, MAX, перекличек и уведомлений" else "Бота ведёт $owner: работаю копией")
    /** Бот здесь и сейчас наш? `false` – Telegram не ответил, а при смене роли процесс завершается. */
    suspend fun confirmOwner(): Boolean {
        val now = guard?.owner(env.webhookBaseUrl)
        if (roleChanged(owner, now)) {
            log.warn("Бота теперь ведёт ${if (ownedHere(now)) "этот экземпляр" else now}: перезапускаюсь")
            exitProcess(1)
        }
        return guard == null || ownedHere(now)
    }
    if (guard != null) CoroutineScope(Dispatchers.IO + SupervisorJob()).launch {
        while (true) {
            delay(1.minutes)
            runCatching { confirmOwner() }
        }
    }
    log.info("Стартую MadiEasy на ${config.host}:${config.port}")
    log.info("Папка webapp: ${config.webappDir.absolutePath} (есть=${config.webappDir.isDirectory})")
    log.info("BOT_TOKEN: ${if (config.botToken == null) "не задан" else "задан"}")
    log.info("WEBAPP_URL: ${config.webappUrl}")

    val cache = CacheService(registry)
    // Кэш на диске: после рестарта, пока МАДИ лежит, отвечаем вчерашними данными, а не 502.
    config.stateDir?.let { File(it, "cache.json.gz") }?.let { file ->
        cache.load(file)
        CoroutineScope(Dispatchers.IO + SupervisorJob()).launch {
            while (true) {
                delay(10.minutes)
                cache.save(file)
            }
        }
    }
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

    val materials = MaterialsService(config.materialsDir)
    log.info("Материалы МАДИ: ${if (materials.available) "свой каталог" else config.materialsUpstream?.let { "у $it" } ?: "выключены"}")

    val knowledge = KnowledgeService(config.materialsDir)
    // Одна модель на поиск по базе и на вопросы боту; без файла оба обходятся без неё.
    val embedder = OnnxEmbedder.load(config.materialsDir?.let { File(it, "model") })
    log.info("Модель помощника: ${if (embedder != null) "загружена" else "нет, поиск по словам"}")
    if (embedder != null) CoroutineScope(Dispatchers.Default + SupervisorJob()).launch { knowledge.index(embedder) }

    val ratings = RatingsService(httpClient, config.lokiUrl, config.ratingsUpstream, File(config.newsDir, "donors.txt"))
    log.info("Рейтинги: ${config.lokiUrl?.let { "Loki $it" } ?: config.ratingsUpstream?.let { "у $it" } ?: "выключены"}")

    // Настройки уведомлений живут рядом с ботом; копии пересылают их туда.
    val notifications = if (config.databaseUrl != null && config.botToken != null) {
        NotificationStore(config.databaseUrl, config.databaseUser, config.databasePassword).takeIf { migrated("уведомлений") { it.migrate() } }
    } else null
    log.info("Уведомления: ${if (notifications != null) "Postgres" else config.notificationsUpstream?.let { "пересылка на $it" } ?: "выключены"}")

    // Переклички – в той же базе, что уведомления.
    val rollcalls = if (config.databaseUrl != null && (config.botToken != null || config.maxBotToken != null)) {
        RollcallStore(config.databaseUrl, config.databaseUser, config.databasePassword).takeIf { migrated("перекличек") { it.migrate() } }
    } else null
    log.info("Переклички: ${if (rollcalls != null) "Postgres" else config.notificationsUpstream?.let { "пересылка на $it" } ?: "выключены"}")

    val bot = config.botToken?.let { token ->
        val telegramBot = TelegramBot(
            client = httpClient,
            token = token,
            webappUrl = config.webappUrl,
            registry = registry,
        )
        val webhookUrl = config.webhookBaseUrl.trimEnd('/') + config.webhookPath
        suspend fun register(): Boolean {
            // Без подтверждения вебхук не трогаем: его мог занять новый владелец.
            if (!confirmOwner()) return false
            val username = telegramBot.resolveUsername()
            log.info("Username бота: ${username ?: "неизвестен"}")
            val ok = telegramBot.setWebhook(webhookUrl)
            log.info("Регистрация webhook: ${if (ok) "ok" else "FAILED"} → $webhookUrl")
            return username != null && ok
        }
        // Telegram недоступен в момент старта — без повтора бот остался бы с
        // username "bot" в ссылках и без вебхука до следующего рестарта.
        if (!runBlocking { register() }) {
            CoroutineScope(Dispatchers.IO + SupervisorJob()).launch {
                // Час попыток: дольше — уже не сетевой сбой, а настройка, и логи не засоряем.
                repeat(60) {
                    delay(1.minutes)
                    if (runCatching { register() }.getOrDefault(false)) return@launch
                }
            }
        }
        telegramBot
    }

    // Вебхук MAX – на адресе webapp, а не на WEBHOOK_BASE_URL.
    val maxBot = config.maxBotToken?.let { MaxBot(httpClient, it, config.maxApiUrl, registry) }
    log.info("Бот MAX: ${if (maxBot == null) "выключен (MAX_BOT_TOKEN не задан)" else "включён"}")
    maxBot?.start(config.webappUrl.trimEnd('/') + MAX_WEBHOOK_PATH, CoroutineScope(Dispatchers.IO + SupervisorJob()))

    embeddedServer(Netty, port = config.port, host = config.host) {
        module(config, service, navigation, news, ratings, bot, registry, notifications, httpClient, materials, knowledge, rollcalls, maxBot, embedder)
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
    materials: MaterialsService,
    knowledge: KnowledgeService = KnowledgeService(null),
    rollcalls: RollcallStore? = null,
    maxBot: MaxBot? = null,
    embedder: Embedder? = null,
) {
    configureCommon()
    configureMetrics(registry)
    // Все имена лимитеров регистрируем одним install — Ktor допускает
    // ровно одну установку плагина RateLimit на приложение.
    install(RateLimit) {
        perIp("app-events")
        perIp("csp")
        if (navigation != null) perIp("nav-route")
    }
    configureSerialization()
    configureCors()
    configureStatusPages()
    // Занятость аудиторий каждый сервер собирает сам: индекс живёт в памяти.
    val rooms = RoomIndex(service, config.stateDir?.let { File(it, "rooms.json.gz") })
    rooms.start(this)
    configureRouting(config, service, navigation, news, ratings, bot, registry, rooms, notifications, httpClient, materials, knowledge, rollcalls, maxBot, embedder)
    if (notifications != null && bot != null) NotificationService(notifications, service, bot, registry).start(this)
}
