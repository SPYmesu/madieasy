package su.spyme.madieasy.data.repository

import androidx.datastore.preferences.core.Preferences
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement

/** Json кэшей и статики: записи прошлых версий с лишними полями читаются без ошибок. */
internal val repoJson = Json { ignoreUnknownKeys = true }

/** Значение по [key], разобранное из JSON; `null`, если ключа нет или запись не читается. */
internal inline fun <reified T> Preferences.decode(key: Preferences.Key<String>): T? =
    this[key]?.let { raw -> runCatching { repoJson.decodeFromString<T>(raw) }.getOrNull() }

/**
 * Список пользовательских записей из DataStore, прочитанный поэлементно.
 * [unreadable] — элементы, которые текущая схема не приняла (запись более новой версии,
 * повреждение); при перезаписи списка их возвращают на место через [encode], иначе один
 * такой элемент стирал бы все остальные. [intact] — `false`, если хранимое значение вообще
 * не список: переписывать его нельзя, потеряется то, что не удалось прочитать.
 */
internal class StoredList<T>(
    val items: List<T>,
    val unreadable: List<JsonElement>,
    val intact: Boolean,
)

/** [fallback] читает элемент в устаревшем формате (`null` — не его формат). */
internal inline fun <reified T> Preferences.decodeList(
    key: Preferences.Key<String>,
    fallback: (JsonElement) -> T? = { null },
): StoredList<T> {
    val raw = this[key] ?: return StoredList(emptyList(), emptyList(), intact = true)
    val array = runCatching { repoJson.parseToJsonElement(raw) as? JsonArray }.getOrNull()
        ?: return StoredList(emptyList(), emptyList(), intact = false)
    val items = mutableListOf<T>()
    val unreadable = mutableListOf<JsonElement>()
    for (element in array) {
        val item = runCatching { repoJson.decodeFromJsonElement<T>(element) }.getOrNull() ?: fallback(element)
        if (item != null) items += item else unreadable += element
    }
    return StoredList(items, unreadable, intact = true)
}

/** JSON списка [items] с непрочитанными элементами в конце. */
internal inline fun <reified T> StoredList<T>.encode(items: List<T>): String =
    JsonArray(items.map { repoJson.encodeToJsonElement(it) } + unreadable).toString()
