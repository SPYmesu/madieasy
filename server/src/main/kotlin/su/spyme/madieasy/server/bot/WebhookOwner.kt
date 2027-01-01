package su.spyme.madieasy.server.bot

import su.spyme.madieasy.server.ServerConfig
import java.net.URI

private fun origin(url: String): String? =
    runCatching { URI(url) }.getOrNull()?.takeIf { it.scheme != null && it.authority != null }?.let { "${it.scheme}://${it.authority}" }

/**
 * Адрес другого экземпляра, которому Telegram сейчас доставляет обновления.
 * `null` – бот наш, ничей или Telegram не ответил.
 */
internal suspend fun TelegramBot.foreignOwner(webhookBaseUrl: String): String? =
    webhookUrl()?.let(::origin)?.takeIf { it != origin(webhookBaseUrl) }

/** Настройки экземпляра, у которого бота забрал [owner]: сам бота не ведёт, запросы пересылает владельцу. */
internal fun ServerConfig.asCopyOf(owner: String): ServerConfig =
    copy(botToken = null, maxBotToken = null, databaseUrl = null, notificationsUpstream = owner)
