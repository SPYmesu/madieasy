package su.spyme.madieasy.data.repository

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import su.spyme.madieasy.data.model.Teacher

class FavoriteTeacherRepository(private val dataStore: DataStore<Preferences>) {
    companion object {
        private val FAV_TEACHERS = stringPreferencesKey("favorite_teachers")
    }
    private val json = Json { ignoreUnknownKeys = true }

    val favoritesFlow: Flow<List<Teacher>> = dataStore.data.map { prefs ->
        val raw = prefs[FAV_TEACHERS] ?: return@map emptyList()
        runCatching { json.decodeFromString<List<Teacher>>(raw) }.getOrDefault(emptyList())
    }

    suspend fun addFavorite(teacher: Teacher) {
        dataStore.edit { prefs ->
            val current = read(prefs).toMutableList()
            if (current.none { it.id == teacher.id }) current.add(teacher)
            prefs[FAV_TEACHERS] = json.encodeToString(current)
        }
    }

    suspend fun removeFavorite(teacherId: Int) {
        dataStore.edit { prefs ->
            val current = read(prefs).toMutableList()
            current.removeAll { it.id == teacherId }
            prefs[FAV_TEACHERS] = json.encodeToString(current)
        }
    }

    private fun read(prefs: Preferences): List<Teacher> {
        val raw = prefs[FAV_TEACHERS] ?: return emptyList()
        return runCatching { json.decodeFromString<List<Teacher>>(raw) }.getOrDefault(emptyList())
    }
}
