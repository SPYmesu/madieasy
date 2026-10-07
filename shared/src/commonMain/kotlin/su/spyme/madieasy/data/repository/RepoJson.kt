package su.spyme.madieasy.data.repository

import androidx.datastore.preferences.core.Preferences
import kotlinx.serialization.json.Json

/** Json кэшей и статики: записи прошлых версий с лишними полями читаются без ошибок. */
internal val repoJson = Json { ignoreUnknownKeys = true }

/** Значение по [key], разобранное из JSON; `null`, если ключа нет или запись не читается. */
internal inline fun <reified T> Preferences.decode(key: Preferences.Key<String>): T? =
    this[key]?.let { raw -> runCatching { repoJson.decodeFromString<T>(raw) }.getOrNull() }
