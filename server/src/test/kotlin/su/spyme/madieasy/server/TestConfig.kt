package su.spyme.madieasy.server

import java.io.File

/** [ServerConfig] без окружения: каталоги указывают в никуда, всё необязательное выключено. */
fun testConfig(
    botToken: String? = null,
    metricsToken: String? = null,
    webhookPath: String = "/bot/webhook",
): ServerConfig = ServerConfig(
    port = 0,
    host = "127.0.0.1",
    botToken = botToken,
    webappUrl = "https://webapp.invalid",
    webhookPath = webhookPath,
    webhookBaseUrl = "https://webhook.invalid",
    webappDir = File("webapp-not-there"),
    metricsToken = metricsToken,
    navDataDir = null,
    newsDir = File("news-not-there"),
    lokiUrl = null,
    ratingsUpstream = null,
    databaseUrl = null,
    databaseUser = "",
    databasePassword = "",
    notificationsUpstream = null,
)
