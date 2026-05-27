package su.spyme.madieasy.server

import java.io.File

data class ServerConfig(
    val port: Int,
    val host: String,
    val botToken: String?,
    val webappUrl: String,
    val webhookPath: String,
    val webappDir: File,
    val telegramApiBaseUrl: String,
) {
    companion object {
        fun fromEnv(): ServerConfig {
            val port = System.getenv("PORT")?.toIntOrNull() ?: 8080
            val host = System.getenv("HOST") ?: "0.0.0.0"
            val botToken = System.getenv("BOT_TOKEN")?.takeIf { it.isNotBlank() }
            val webappUrl = System.getenv("WEBAPP_URL") ?: "https://madieasy.spyme.su"
            val webhookPath = System.getenv("WEBHOOK_PATH") ?: "/bot/webhook"
            val webappDirEnv = System.getenv("WEBAPP_DIR")
            val webappDir = if (webappDirEnv != null) {
                File(webappDirEnv)
            } else {
                // Default: relative to the running directory (project root in dev)
                File("webapp").takeIf { it.isDirectory }
                    ?: File("../webapp").takeIf { it.isDirectory }
                    ?: File("webapp") // fallback (will fail loudly when first request hits)
            }
            val telegramApiBaseUrl = System.getenv("TELEGRAM_API_BASE_URL")
                ?: "https://api.telegram.org"
            return ServerConfig(
                port = port,
                host = host,
                botToken = botToken,
                webappUrl = webappUrl,
                webhookPath = webhookPath,
                webappDir = webappDir,
                telegramApiBaseUrl = telegramApiBaseUrl,
            )
        }
    }
}
