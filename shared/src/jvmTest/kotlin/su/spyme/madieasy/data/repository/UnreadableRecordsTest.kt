package su.spyme.madieasy.data.repository

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import su.spyme.madieasy.data.model.LessonNote
import su.spyme.madieasy.data.model.LessonPin
import su.spyme.madieasy.data.model.ScheduleSubject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Запись в списки заметок, пинов и избранного не должна стирать то, что не удалось прочитать
 * (запись новой версии приложения, повреждённый элемент): иначе один такой элемент
 * уносит всё остальное при ближайшем сохранении.
 */
class UnreadableRecordsTest {

    private fun json(raw: String): JsonElement = Json.parseToJsonElement(raw)

    private val goodNote = """{"subject":"Физика","dayOfWeek":2,"text":"a","updatedAt":1,"owner":"g:1"}"""
    // Нет обязательных полей — как запись, которую текущая схема не принимает.
    private val badNote = """{"subject":"Химия","dayOfWeek":"вторник","kind":"new"}"""
    private val note = LessonNote("Алгебра", 3, "b", 2, owner = "g:1")

    @Test
    fun saveNoteKeepsUnreadableNotes() = runBlocking {
        TestStore().use { store ->
            store.put("lesson_notes", "[$goodNote,$badNote]")
            NoteRepository(store.dataStore).saveNote(note, replacing = null)
            val stored = store.elements("lesson_notes")
            assertEquals(3, stored.size)
            assertTrue(json(badNote) in stored)
            assertTrue(json(goodNote) in stored)
        }
    }

    @Test
    fun deleteNoteKeepsUnreadableNotes() = runBlocking {
        TestStore().use { store ->
            store.put("lesson_notes", "[$goodNote,$badNote]")
            val repo = NoteRepository(store.dataStore)
            repo.deleteNote(repo.notesFlow.first().single())
            assertEquals(listOf(json(badNote)), store.elements("lesson_notes"))
        }
    }

    @Test
    fun claimLegacyNotesKeepsUnreadableNotes() = runBlocking {
        TestStore().use { store ->
            val legacy = """{"subject":"Физика","dayOfWeek":2,"text":"a","updatedAt":1}"""
            store.put("lesson_notes", "[$legacy,$badNote]")
            NoteRepository(store.dataStore).claimLegacyNotes("g:9")
            assertTrue(json(badNote) in store.elements("lesson_notes"))
            assertEquals("g:9", NoteRepository(store.dataStore).notesFlow.first().single().owner)
        }
    }

    @Test
    fun noteWriteIsRefusedWhenStoredValueIsNotAList() = runBlocking {
        TestStore().use { store ->
            store.put("lesson_notes", "не json")
            NoteRepository(store.dataStore).saveNote(note, replacing = null)
            assertEquals("не json", store.raw("lesson_notes"))
        }
    }

    // Недели с запасом в будущее: чистка пинов старше двух недель их не трогает.
    private val goodPin = """{"weekStartEpochDays":100000,"dayOfWeekIso":1,"timeSlot":"09:00","pinnedSubject":"Физика","owner":"g:1"}"""
    private val badPin = """{"weekStartEpochDays":"никогда","timeSlot":5}"""

    @Test
    fun pinLessonKeepsUnreadablePins() = runBlocking {
        TestStore().use { store ->
            store.put("lesson_pins", "[$goodPin,$badPin]")
            PinRepository(store.dataStore).pinLesson(LessonPin(100000, 2, "10:45", "Химия", "g:1"))
            val stored = store.elements("lesson_pins")
            assertEquals(3, stored.size)
            assertTrue(json(badPin) in stored)
        }
    }

    @Test
    fun unpinLessonAndClaimLegacyKeepUnreadablePins() = runBlocking {
        TestStore().use { store ->
            val legacy = """{"weekStartEpochDays":100000,"dayOfWeekIso":3,"timeSlot":"09:00","pinnedSubject":"Физика"}"""
            store.put("lesson_pins", "[$goodPin,$legacy,$badPin]")
            val repo = PinRepository(store.dataStore)
            repo.claimLegacyPins("g:9")
            repo.unpinLesson(100000, 1, "09:00", "g:1")
            val stored = store.elements("lesson_pins")
            assertEquals(2, stored.size)
            assertTrue(json(badPin) in stored)
            assertEquals("g:9", repo.pinsFlow.first().single().owner)
        }
    }

    @Test
    fun favouritesKeepUnreadableEntries() = runBlocking {
        TestStore().use { store ->
            val good = """{"displayName":"Фурсов С.Б.","fullTimeId":7,"fullTimeName":"Фурсов С.Б."}"""
            val bad = """{"фамилия":"неизвестное поле без displayName"}"""
            store.put("favorite_teachers", "[$good,$bad]")
            val repo = FavoriteTeacherRepository(store.dataStore)
            repo.addFavorite(ScheduleSubject.Teacher("Аббасов Э.М.", fullTimeId = 1))
            repo.removeFavorite(ScheduleSubject.Teacher("Фурсов С.Б.", fullTimeId = 7))
            val stored = store.elements("favorite_teachers")
            assertEquals(2, stored.size)
            assertTrue(json(bad) in stored)
        }
    }
}
