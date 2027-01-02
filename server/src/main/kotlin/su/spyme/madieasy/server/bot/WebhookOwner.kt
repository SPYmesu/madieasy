package su.spyme.madieasy.server.bot

import su.spyme.madieasy.server.ServerConfig
import java.net.URI

/** Вебхук смотрит сюда. */
internal const val OWNER_SELF = "self"

/** Вебхук снят: бота может занять тот, кто запускается. */
internal const val OWNER_NONE = ""

/** Вести ли бота здесь при таком владельце. */
internal fun ownedHere(owner: String?): Boolean = owner == OWNER_SELF || owner == OWNER_NONE

/** Схема, хост и порт в одном написании: Telegram вправе вернуть адрес не таким, каким его дали. */
private fun origin(url: String): String? {
    val uri = runCatching { URI(url.trim()) }.getOrNull() ?: return null
    val scheme = uri.scheme?.lowercase() ?: return null
    val host = uri.host?.lowercase() ?: return null
    val port = uri.port.takeUnless { it == -1 || it == 443 && scheme == "https" || it == 80 && scheme == "http" }
    return "$scheme://$host${port?.let { ":$it" }.orEmpty()}"
}

/**
 * Кто ведёт бота: [OWNER_SELF], [OWNER_NONE], адрес другого экземпляра или `null`, если Telegram
 * не ответил. Молчание – не разрешение вести бота: его мог забрать другой.
 */
internal suspend fun TelegramBot.owner(webhookBaseUrl: String): String? {
    val own = requireNotNull(origin(webhookBaseUrl)) { "WEBHOOK_BASE_URL: нужен полный адрес со схемой" }
    val url = webhookUrl() ?: return null
    return if (url.isEmpty()) OWNER_NONE else origin(url)?.takeIf { it != own } ?: OWNER_SELF
}

/**
 * Пора ли перезапуститься в другой роли. Копия не подхватывает бота, когда вебхук
 * просто сняли: это могли сделать на минуту, чтобы отдать его третьему.
 */
internal fun roleChanged(started: String?, now: String?): Boolean = when {
    now == null -> false
    started == null -> true
    ownedHere(started) -> !ownedHere(now)
    else -> now != started && now != OWNER_NONE
}

/**
 * Настройки экземпляра, который бота не ведёт: запросы пересылает владельцу [owner].
 * Владелец ещё неизвестен (`null`) – всё это выключено, пока Telegram не ответит. MAX,
 * переклички и уведомления тоже: база у них общая с ботом, и у второго экземпляра она старая.
 */
internal fun ServerConfig.asCopyOf(owner: String?): ServerConfig =
    copy(botToken = null, maxBotToken = null, databaseUrl = null, notificationsUpstream = owner ?: notificationsUpstream)
