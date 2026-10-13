package su.spyme.madieasy.data.repository

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import su.spyme.madieasy.data.model.LessonNote

class NoteRepository(private val dataStore: DataStore<Preferences>) {
    companion object {
        private val LESSON_NOTES = stringPreferencesKey("lesson_notes")
    }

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
            val stored = prefs.decodeList<LessonNote>(LESSON_NOTES)
            if (!stored.intact) return@edit
            val next = block(stored.items)
            if (next != stored.items) prefs[LESSON_NOTES] = stored.encode(next)
        }
    }

    private fun readNotes(prefs: Preferences): List<LessonNote> =
        prefs.decodeList<LessonNote>(LESSON_NOTES).items
}
