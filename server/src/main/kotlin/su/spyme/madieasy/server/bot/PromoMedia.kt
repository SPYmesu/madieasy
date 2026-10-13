package su.spyme.madieasy.server.bot

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import org.slf4j.LoggerFactory
import java.io.File
import java.security.MessageDigest

/**
 * Скриншоты рекламной карточки бота — JPEG из `webapp/promo/shots`.
 *
 * Rich-сообщение из inline-режима может показать только файлы, уже
 * загруженные в Telegram, — поэтому при первом запросе бот один раз
 * отправляет скриншоты в админский чат, запоминает их `file_id` и удаляет
 * сообщения. Ключ кэша — хэш файла: заменили скриншот — он загрузится заново.
 */
class PromoMedia(
    private val bot: TelegramBot,
    private val shotsDir: File,
    private val cacheFile: File?,
    private val uploadChatId: Long?,
) {
    private val log = LoggerFactory.getLogger("PromoMedia")
    private val mutex = Mutex()
    private val fileIds = mutableMapOf<String, String>()
    private var loaded = false

    /** `file_id` скриншотов по порядку имён файлов или null, если загрузить не вышло. */
    suspend fun fileIds(): List<String>? = mutex.withLock {
        if (uploadChatId == null) return null
        val shots = shotsDir.listFiles { f -> f.extension == "jpg" }?.sortedBy { it.name }.orEmpty()
        if (shots.isEmpty()) return null
        if (!loaded) {
            loaded = true
            cacheFile?.takeIf { it.isFile }?.let { file ->
                runCatching { Json.parseToJsonElement(file.readText()).jsonObject }.getOrNull()
                    ?.forEach { (hash, id) -> (id as? JsonPrimitive)?.contentOrNull?.let { fileIds[hash] = it } }
            }
        }
        val result = shots.map { shot ->
            val bytes = shot.readBytes()
            val hash = sha256(bytes)
            fileIds[hash] ?: (bot.uploadPhoto(uploadChatId, bytes, shot.name) ?: return null).also {
                fileIds[hash] = it
                log.info("Скриншот промо ${shot.name} загружен в Telegram")
            }
        }
        cacheFile?.let { file ->
            runCatching {
                file.parentFile?.mkdirs()
                file.writeText(JsonObject(fileIds.mapValues { JsonPrimitive(it.value) }).toString())
            }.onFailure { log.warn("Не сохранил file_id промо: ${it.message}") }
        }
        result
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
