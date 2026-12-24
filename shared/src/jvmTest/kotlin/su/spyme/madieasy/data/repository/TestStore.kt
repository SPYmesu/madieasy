package su.spyme.madieasy.data.repository

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import java.nio.file.Files

/** Настоящий DataStore на временном файле — как на устройстве, только без Android. */
class TestStore : AutoCloseable {
    private val dir = Files.createTempDirectory("madieasy-prefs").toFile()
    private val scope = CoroutineScope(Dispatchers.IO + Job())

    val dataStore: DataStore<Preferences> = PreferenceDataStoreFactory.create(scope = scope) {
        dir.resolve("test.preferences_pb")
    }

    suspend fun put(key: String, raw: String) {
        dataStore.edit { it[stringPreferencesKey(key)] = raw }
    }

    /** Список групп, полученный от МАДИ в момент [at]. */
    suspend fun putGroups(raw: String, at: Long = System.currentTimeMillis()) {
        dataStore.edit {
            it[stringPreferencesKey("cached_groups")] = raw
            it[longPreferencesKey("cached_groups_at")] = at
        }
    }

    suspend fun raw(key: String): String? = dataStore.data.first()[stringPreferencesKey(key)]

    suspend fun array(key: String): JsonArray = Json.parseToJsonElement(raw(key)!!) as JsonArray

    suspend fun elements(key: String): List<JsonElement> = array(key).toList()

    override fun close() {
        scope.cancel()
        dir.deleteRecursively()
    }
}
