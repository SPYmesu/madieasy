package su.spyme.madieasy.data.repository

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import su.spyme.madieasy.data.model.DayEvent
import su.spyme.madieasy.data.model.LessonNote
import su.spyme.madieasy.data.model.ScheduleSubject
import su.spyme.madieasy.data.repository.ScheduleRepository.Companion.ownerNow

class NoteRepository(private val dataStore: DataStore<Preferences>) {
    companion object {
        private val LESSON_NOTES = stringPreferencesKey("lesson_notes")
        private val DAY_EVENTS = stringPreferencesKey("day_events")

        /** Группа получила новый id: её заметки и события переходят к нему – в той же записи, что и выбор. */
        internal fun moveOwner(prefs: MutablePreferences, from: String, to: String) {
            prefs.update(LESSON_NOTES) { notes: List<LessonNote> -> notes.map { if (it.owner == from) it.copy(owner = to) else it } }
            prefs.update(DAY_EVENTS) { events: List<DayEvent> -> events.map { if (it.owner == from) it.copy(owner = to) else it } }
        }

        private inline fun <reified T> MutablePreferences.update(key: Preferences.Key<String>, block: (List<T>) -> List<T>) {
            val stored = decodeList<T>(key)
            if (!stored.intact) return
            val next = block(stored.items)
            if (next != stored.items) this[key] = stored.encode(next)
        }
    }

    val notesFlow: Flow<List<LessonNote>> = dataStore.data.map { readNotes(it) }

    val eventsFlow: Flow<List<DayEvent>> = dataStore.data.map { it.decodeList<DayEvent>(DAY_EVENTS).items }

    // Владельца уточняем внутри записи по [screen] – субъекту экрана: пока открыт диалог, его
    // группа могла получить новый id, и записи уже перешли к нему (см. ownerNow).

    /** Кладёт [note] вместо [replacing] (её могли перевести из «каждую неделю» в разовую). */
    suspend fun saveNote(note: LessonNote, replacing: LessonNote?, screen: ScheduleSubject? = null) =
        update(LESSON_NOTES) { notes: List<LessonNote> ->
            val owned = note.copy(owner = ownerNow(this, screen, note.owner))
            val replaced = replacing?.copy(owner = owned.owner)
            notes.filterNot { it.sameSlot(owned) || (replaced != null && it.sameSlot(replaced)) } + owned
        }

    suspend fun deleteNote(note: LessonNote, screen: ScheduleSubject? = null) = update(LESSON_NOTES) { notes: List<LessonNote> ->
        val owned = note.copy(owner = ownerNow(this, screen, note.owner))
        notes.filterNot { it.sameSlot(owned) }
    }

    /** Новое событие или правка прежнего с тем же [DayEvent.id]. */
    suspend fun saveEvent(event: DayEvent, screen: ScheduleSubject? = null) = update(DAY_EVENTS) { events: List<DayEvent> ->
        val owner = events.find { it.id == event.id }?.owner ?: ownerNow(this, screen, event.owner)
        events.filterNot { it.id == event.id } + event.copy(owner = owner)
    }

    suspend fun deleteEvent(event: DayEvent) = update(DAY_EVENTS) { events: List<DayEvent> ->
        events.filterNot { it.id == event.id }
    }

    /** Заметки без владельца — из версий до привязки к группе — отдаёт [owner]. */
    suspend fun claimLegacyNotes(owner: String) = update(LESSON_NOTES) { notes: List<LessonNote> ->
        if (notes.none { it.owner.isEmpty() }) notes
        else notes.map { if (it.owner.isEmpty()) it.copy(owner = owner) else it }
    }

    private suspend inline fun <reified T> update(key: Preferences.Key<String>, crossinline block: Preferences.(List<T>) -> List<T>) {
        dataStore.edit { prefs -> prefs.update<T>(key) { prefs.block(it) } }
    }

    private fun readNotes(prefs: Preferences): List<LessonNote> =
        prefs.decodeList<LessonNote>(LESSON_NOTES).items
}
