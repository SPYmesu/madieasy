package su.spyme.madieasy.server

import java.io.File

data class ServerConfig(
    val port: Int,
    val host: String,
    val botToken: String?,
    val webappUrl: String,
    val webhookPath: String,
    /**
     * База URL, по которой Telegram достучится до вебхука. Отдельна от
     * [webappUrl]: WebApp отдаётся с российского адреса, а исходящие
     * соединения к api.telegram.org оттуда не проходят, поэтому бот живёт
     * на другом хосте и под своим именем.
     */
    val webhookBaseUrl: String,
    /**
     * Токен бота есть у нескольких экземпляров (`WEBHOOK_GUARD=1`), а ведёт
     * бота тот, на кого смотрит вебхук. Остальные вебхук не перехватывают и
     * работают копиями. Чтобы перевести бота, вебхук сначала снимают
     * (deleteWebhook), потом запускают нового владельца.
     */
    val webhookGuard: Boolean = false,
    val webappDir: File,
    /** Токен для /metrics. Если null — эндпоинт возвращает 503. */
    val metricsToken: String?,
    /**
     * С каких адресов пускать на /metrics (`METRICS_ALLOW`: адреса и подсети
     * IPv4 через запятую, `192.0.2.0/24,198.51.100.1`). Приложение доступно
     * через несколько входов, и ограничивать на каждом ненадёжно. Пусто –
     * пускаем всех, дальше решает токен.
     */
    val metricsAllow: List<String> = emptyList(),
    /**
     * Директория с данными indoor-навигации (buildings.json, aliases.json,
     * campus.json, graphs/&#42;.json). Если null или директории нет —
     * навигационные эндпоинты не регистрируются.
     */
    val navDataDir: File?,
    /**
     * Директория с файлами новостей (`YYYY-MM-DD-slug.md` / `.html`).
     * Задаётся env `NEWS_DIR`; в dev ищется папка `news/` рядом с CWD.
     * Если папки нет — эндпоинт `/api/news` просто отдаёт пустой список.
     */
    val newsDir: File,
    /** Loki для рейтингов (`LOKI_URL`). Без него рейтинги берутся у `RATINGS_UPSTREAM`. */
    val lokiUrl: String?,
    /** Сервер с Loki, у которого этот экземпляр берёт рейтинги (`RATINGS_UPSTREAM`). */
    val ratingsUpstream: String?,
    /**
     * Postgres с настройками уведомлений бота (`DATABASE_URL`, JDBC). Есть
     * только у экземпляра с ботом; без него и без токена уведомления не работают.
     */
    val databaseUrl: String?,
    val databaseUser: String,
    val databasePassword: String,
    /** Экземпляр с ботом, которому копия пересылает настройки уведомлений (`NOTIFICATIONS_UPSTREAM`). */
    val notificationsUpstream: String?,
    /** Каталог состояния, переживающего перезапуск (`STATE_DIR`): снимок занятости аудиторий. */
    val stateDir: File? = null,
    /** Чат владельца (`ADMIN_CHAT_ID`): туда бот один раз загружает скриншоты рекламной карточки. */
    val adminChatId: Long? = null,
    /** Каталог «Материалов МАДИ» (`MATERIALS_DIR`, собирает `tools/madi-materials`). */
    val materialsDir: File? = null,
    /** Экземпляр с каталогом, куда копия без него пересылает материалы и пересдачи (`MATERIALS_UPSTREAM`). */
    val materialsUpstream: String? = null,
    /** Токен бота MAX (`MAX_BOT_TOKEN`). */
    val maxBotToken: String? = null,
    /** Адрес Bot API MAX (`MAX_API_URL`). У нового `platform-api2.max.ru` сертификат Минцифры, JVM ему не доверяет. */
    val maxApiUrl: String = "https://platform-api.max.ru",
) {
    companion object {
        fun fromEnv(): ServerConfig {
            val port = System.getenv("PORT")?.toIntOrNull() ?: 8080
            val host = System.getenv("HOST") ?: "0.0.0.0"
            val botToken = System.getenv("BOT_TOKEN")?.takeIf { it.isNotBlank() }
            val webappUrl = System.getenv("WEBAPP_URL") ?: "https://madieasy.spyme.su"
            val webhookPath = System.getenv("WEBHOOK_PATH") ?: "/bot/webhook"
            val webhookBaseUrl = System.getenv("WEBHOOK_BASE_URL")
                ?.takeIf { it.isNotBlank() }
                ?: webappUrl
            val webappDirEnv = System.getenv("WEBAPP_DIR")
            val webappDir = if (webappDirEnv != null) {
                File(webappDirEnv)
            } else {
                // По умолчанию ищем папку webapp/ относительно текущего
                // каталога — в dev это корень проекта.
                File("webapp").takeIf { it.isDirectory }
                    ?: File("../webapp").takeIf { it.isDirectory }
                    ?: File("webapp") // если папки нет — упадёт на первом же запросе, и это нормально
            }
            val metricsToken = System.getenv("METRICS_TOKEN")?.takeIf { it.isNotBlank() }
            val metricsAllow = System.getenv("METRICS_ALLOW").orEmpty()
                .split(',').map { it.trim() }.filter { it.isNotEmpty() }
            val navDataDir = System.getenv("NAV_DATA_DIR")
                ?.takeIf { it.isNotBlank() }
                ?.let(::File)
                ?.takeIf { it.isDirectory }
            val newsDir = System.getenv("NEWS_DIR")
                ?.takeIf { it.isNotBlank() }
                ?.let(::File)
                ?: File("news").takeIf { it.isDirectory }
                ?: File("../news").takeIf { it.isDirectory }
                ?: File("news") // папки может не быть — список новостей будет пустым
            return ServerConfig(
                port = port,
                host = host,
                botToken = botToken,
                webappUrl = webappUrl,
                webhookPath = webhookPath,
                webhookBaseUrl = webhookBaseUrl,
                webhookGuard = System.getenv("WEBHOOK_GUARD") == "1",
                webappDir = webappDir,
                metricsToken = metricsToken,
                metricsAllow = metricsAllow,
                navDataDir = navDataDir,
                newsDir = newsDir,
                lokiUrl = System.getenv("LOKI_URL")?.takeIf { it.isNotBlank() }?.trimEnd('/'),
                ratingsUpstream = System.getenv("RATINGS_UPSTREAM")?.takeIf { it.isNotBlank() }?.trimEnd('/'),
                databaseUrl = System.getenv("DATABASE_URL")?.takeIf { it.isNotBlank() },
                databaseUser = System.getenv("DATABASE_USER").orEmpty(),
                databasePassword = System.getenv("DATABASE_PASSWORD").orEmpty(),
                notificationsUpstream = System.getenv("NOTIFICATIONS_UPSTREAM")?.takeIf { it.isNotBlank() }?.trimEnd('/'),
                stateDir = System.getenv("STATE_DIR")?.takeIf { it.isNotBlank() }?.let(::File),
                adminChatId = System.getenv("ADMIN_CHAT_ID")?.trim()?.toLongOrNull(),
                materialsDir = System.getenv("MATERIALS_DIR")?.takeIf { it.isNotBlank() }?.let(::File),
                materialsUpstream = System.getenv("MATERIALS_UPSTREAM")?.takeIf { it.isNotBlank() }?.trimEnd('/'),
                maxBotToken = System.getenv("MAX_BOT_TOKEN")?.takeIf { it.isNotBlank() },
                maxApiUrl = System.getenv("MAX_API_URL")?.takeIf { it.isNotBlank() }?.trimEnd('/') ?: "https://platform-api.max.ru",
            )
        }
    }
}
