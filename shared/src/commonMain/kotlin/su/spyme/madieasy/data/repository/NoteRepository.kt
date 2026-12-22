package su.spyme.madieasy.data.repository

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import su.spyme.madieasy.data.model.DayEvent
import su.spyme.madieasy.data.model.LessonNote

class NoteRepository(private val dataStore: DataStore<Preferences>) {
    companion object {
        private val LESSON_NOTES = stringPreferencesKey("lesson_notes")
        private val DAY_EVENTS = stringPreferencesKey("day_events")
    }

    val notesFlow: Flow<List<LessonNote>> = dataStore.data.map { readNotes(it) }

    val eventsFlow: Flow<List<DayEvent>> = dataStore.data.map { it.decodeList<DayEvent>(DAY_EVENTS).items }

    /** Кладёт [note] вместо [replacing] (её могли перевести из «каждую неделю» в разовую). */
    suspend fun saveNote(note: LessonNote, replacing: LessonNote?) = update(LESSON_NOTES) { notes: List<LessonNote> ->
        notes.filterNot { it.sameSlot(note) || (replacing != null && it.sameSlot(replacing)) } + note
    }

    suspend fun deleteNote(note: LessonNote) = update(LESSON_NOTES) { notes: List<LessonNote> ->
        notes.filterNot { it.sameSlot(note) }
    }

    /** Новое событие или правка прежнего с тем же [DayEvent.id]. */
    suspend fun saveEvent(event: DayEvent) = update(DAY_EVENTS) { events: List<DayEvent> ->
        events.filterNot { it.id == event.id } + event
    }

    suspend fun deleteEvent(event: DayEvent) = update(DAY_EVENTS) { events: List<DayEvent> ->
        events.filterNot { it.id == event.id }
    }

    /** Заметки без владельца — из версий до привязки к группе — отдаёт [owner]. */
    suspend fun claimLegacyNotes(owner: String) = update(LESSON_NOTES) { notes: List<LessonNote> ->
        if (notes.none { it.owner.isEmpty() }) notes
        else notes.map { if (it.owner.isEmpty()) it.copy(owner = owner) else it }
    }

    /** Группа получила новый id: её заметки и события переходят к нему. */
    suspend fun moveOwner(from: String, to: String) {
        update(LESSON_NOTES) { notes: List<LessonNote> -> notes.map { if (it.owner == from) it.copy(owner = to) else it } }
        update(DAY_EVENTS) { events: List<DayEvent> -> events.map { if (it.owner == from) it.copy(owner = to) else it } }
    }

    private suspend inline fun <reified T> update(key: Preferences.Key<String>, crossinline block: (List<T>) -> List<T>) {
        dataStore.edit { prefs ->
            val stored = prefs.decodeList<T>(key)
            if (!stored.intact) return@edit
            val next = block(stored.items)
            if (next != stored.items) prefs[key] = stored.encode(next)
        }
    }

    private fun readNotes(prefs: Preferences): List<LessonNote> =
        prefs.decodeList<LessonNote>(LESSON_NOTES).items
}
