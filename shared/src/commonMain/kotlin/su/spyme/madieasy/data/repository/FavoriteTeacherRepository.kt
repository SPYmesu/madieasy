package su.spyme.madieasy.data.repository

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.decodeFromJsonElement
import su.spyme.madieasy.data.model.ScheduleSubject
import su.spyme.madieasy.data.model.Teacher

/**
 * Избранные преподаватели. Храним субъект целиком — очный id, полное имя и
 * заочный ключ, — иначе у преподавателя, который есть только в заочном
 * расписании, избранного не было вовсе, а у остальных при открытии из
 * избранного терялись заочные пары. Так же устроено в webapp.
 */
class FavoriteTeacherRepository(private val dataStore: DataStore<Preferences>) {
    companion object {
        private val FAV_TEACHERS = stringPreferencesKey("favorite_teachers")

        /** Стабильный ключ: очный id, а у заочного-только препода — его ключ. */
        fun favKey(teacher: ScheduleSubject.Teacher): String =
            teacher.fullTimeId?.let { "id:$it" } ?: "ex:${teacher.extramuralKey.orEmpty()}"
    }

    val favoritesFlow: Flow<List<ScheduleSubject.Teacher>> = dataStore.data.map { read(it).items }

    suspend fun addFavorite(teacher: ScheduleSubject.Teacher) = update { current ->
        if (current.none { favKey(it) == favKey(teacher) }) current + teacher else current
    }

    suspend fun removeFavorite(teacher: ScheduleSubject.Teacher) = update { current ->
        current.filterNot { favKey(it) == favKey(teacher) }
    }

    private suspend fun update(block: (List<ScheduleSubject.Teacher>) -> List<ScheduleSubject.Teacher>) {
        dataStore.edit { prefs ->
            val stored = read(prefs)
            if (!stored.intact) return@edit
            prefs[FAV_TEACHERS] = stored.encode(block(stored.items))
        }
    }

    // Старая схема — только очный преподаватель, {id, name}. Мигрируем
    // при чтении: перезапишется само при первом изменении списка.
    private fun read(prefs: Preferences): StoredList<ScheduleSubject.Teacher> =
        prefs.decodeList(FAV_TEACHERS) { element ->
            runCatching { repoJson.decodeFromJsonElement<Teacher>(element) }.getOrNull()?.let {
                ScheduleSubject.Teacher(
                    displayName = it.name,
                    fullTimeId = it.id,
                    fullTimeName = it.name,
                )
            }
        }
}
