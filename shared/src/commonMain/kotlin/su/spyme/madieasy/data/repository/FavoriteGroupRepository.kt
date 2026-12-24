package su.spyme.madieasy.data.repository

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringSetPreferencesKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/**
 * Избранные группы, очные и заочные. Храним только имена: id очной группы
 * может смениться, актуальный берётся из списка групп.
 */
class FavoriteGroupRepository(private val dataStore: DataStore<Preferences>) {
    private val key = stringSetPreferencesKey("favorite_groups")

    val favoritesFlow: Flow<Set<String>> = dataStore.data.map { it[key].orEmpty() }

    suspend fun toggle(name: String) {
        dataStore.edit { prefs ->
            val current = prefs[key].orEmpty()
            prefs[key] = if (name in current) current - name else current + name
        }
    }
}
