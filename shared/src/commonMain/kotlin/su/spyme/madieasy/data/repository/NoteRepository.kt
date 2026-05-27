package su.spyme.madieasy.data.repository

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.datetime.Clock
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import su.spyme.madieasy.data.model.LessonNote

class NoteRepository(private val dataStore: DataStore<Preferences>) {
    companion object {
        private val LESSON_NOTES = stringPreferencesKey("lesson_notes")
    }

    private val json = Json { ignoreUnknownKeys = true }

    val notesFlow: Flow<List<LessonNote>> = dataStore.data.map { prefs ->
        val raw = prefs[LESSON_NOTES] ?: return@map emptyList()
        runCatching { json.decodeFromString<List<LessonNote>>(raw) }.getOrDefault(emptyList())
    }

    suspend fun saveNote(subject: String, dayOfWeek: Int, text: String) {
        dataStore.edit { prefs ->
            val current = readNotes(prefs).toMutableList()
            current.removeAll { it.subject == subject && it.dayOfWeek == dayOfWeek }
            current.add(LessonNote(subject, dayOfWeek, text, Clock.System.now().toEpochMilliseconds()))
            prefs[LESSON_NOTES] = json.encodeToString(current)
        }
    }

    suspend fun deleteNote(subject: String, dayOfWeek: Int) {
        dataStore.edit { prefs ->
            val current = readNotes(prefs).toMutableList()
            current.removeAll { it.subject == subject && it.dayOfWeek == dayOfWeek }
            prefs[LESSON_NOTES] = json.encodeToString(current)
        }
    }

    private fun readNotes(prefs: Preferences): List<LessonNote> {
        val raw = prefs[LESSON_NOTES] ?: return emptyList()
        return runCatching { json.decodeFromString<List<LessonNote>>(raw) }.getOrDefault(emptyList())
    }
}
