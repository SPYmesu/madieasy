package su.spyme.madieasy.data.repository

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import su.spyme.madieasy.data.model.LessonNote

class NoteRepository(private val dataStore: DataStore<Preferences>) {
    companion object {
        private val LESSON_NOTES = stringPreferencesKey("lesson_notes")
    }

    private val json = Json { ignoreUnknownKeys = true }

    val notesFlow: Flow<List<LessonNote>> = dataStore.data.map { readNotes(it) }

    /** Кладёт [note] вместо [replacing] (её могли перевести из «каждую неделю» в разовую). */
    suspend fun saveNote(note: LessonNote, replacing: LessonNote?) = update { notes ->
        notes.filterNot { it.sameSlot(note) || (replacing != null && it.sameSlot(replacing)) } + note
    }

    suspend fun deleteNote(note: LessonNote) = update { notes -> notes.filterNot { it.sameSlot(note) } }

    /** Заметки без владельца — из версий до привязки к группе — отдаёт [owner]. */
    suspend fun claimLegacyNotes(owner: String) = update { notes ->
        if (notes.none { it.owner.isEmpty() }) notes
        else notes.map { if (it.owner.isEmpty()) it.copy(owner = owner) else it }
    }

    private suspend fun update(block: (List<LessonNote>) -> List<LessonNote>) {
        dataStore.edit { prefs ->
            val current = readNotes(prefs)
            val next = block(current)
            if (next != current) prefs[LESSON_NOTES] = json.encodeToString(next)
        }
    }

    private fun readNotes(prefs: Preferences): List<LessonNote> {
        val raw = prefs[LESSON_NOTES] ?: return emptyList()
        return runCatching { json.decodeFromString<List<LessonNote>>(raw) }.getOrDefault(emptyList())
    }
}
