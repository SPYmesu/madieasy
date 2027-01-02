package su.spyme.madieasy.server.bot

import su.spyme.madieasy.server.ServerConfig
import java.net.URI

/** Бот ведётся здесь: вебхук наш или ничей. */
internal const val OWNER_SELF = ""

/** Схема, хост и порт в одном написании: Telegram вправе вернуть адрес не таким, каким его дали. */
private fun origin(url: String): String? {
    val uri = runCatching { URI(url.trim()) }.getOrNull() ?: return null
    val scheme = uri.scheme?.lowercase() ?: return null
    val host = uri.host?.lowercase() ?: return null
    val port = uri.port.takeUnless { it == -1 || it == 443 && scheme == "https" || it == 80 && scheme == "http" }
    return "$scheme://$host${port?.let { ":$it" }.orEmpty()}"
}

/**
 * Кто ведёт бота: [OWNER_SELF], адрес другого экземпляра или `null`, если Telegram
 * не ответил. Молчание – не разрешение вести бота: его мог забрать другой.
 */
internal suspend fun TelegramBot.owner(webhookBaseUrl: String): String? {
    val own = requireNotNull(origin(webhookBaseUrl)) { "WEBHOOK_BASE_URL: нужен полный адрес со схемой" }
    val url = webhookUrl() ?: return null
    return if (url.isEmpty()) OWNER_SELF else origin(url)?.takeIf { it != own } ?: OWNER_SELF
}

/**
 * Пора ли перезапуститься в другой роли. Копия не подхватывает бота, когда вебхук
 * просто пропал: его могли снять на минуту, чтобы отдать третьему.
 */
internal fun roleChanged(started: String?, now: String?): Boolean =
    now != null && now != started && (started.isNullOrEmpty() || now != OWNER_SELF)

/**
 * Настройки экземпляра, который бота не ведёт: запросы пересылает владельцу [owner].
 * Владелец ещё неизвестен (`null`) – бот выключен, пока Telegram не ответит.
 */
internal fun ServerConfig.asCopyOf(owner: String?): ServerConfig =
    copy(botToken = null, maxBotToken = null, databaseUrl = null, notificationsUpstream = owner ?: notificationsUpstream)
