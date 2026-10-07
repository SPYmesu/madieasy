package su.spyme.madieasy.data.model

import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class LessonNoteTest {

    private val wed = LocalDate(2026, 10, 7)
    private val nextWed = LocalDate(2026, 10, 14)
    private fun note(text: String, owner: String = "g:1", date: String = "") =
        LessonNote("Электроника", dayOfWeek = 3, text = text, updatedAt = 0, owner = owner, date = date)

    @Test
    fun onceNoteOnlyOnItsDateAndWinsOverWeekly() {
        val notes = listOf(note("каждую неделю"), note("сдать отчёт", date = "2026-10-07"))
        assertEquals("сдать отчёт", notes.noteFor("g:1", "Электроника", wed)?.text)
        assertEquals("каждую неделю", notes.noteFor("g:1", "Электроника", nextWed)?.text)
    }

    @Test
    fun otherGroupDoesNotSeeTheNote() {
        assertNull(listOf(note("моя")).noteFor("g:2", "Электроника", wed))
    }

    @Test
    fun ownerKeyPerSubjectKind() {
        assertEquals("g:90487", ScheduleSubject.FullTimeGroup(90487, "2бИВТ2").noteOwner)
        assertEquals("z:1зБАК", ScheduleSubject.ExtramuralGroup("1зБАК").noteOwner)
        assertEquals("t:7", ScheduleSubject.Teacher("Фурсов С.Б.", fullTimeId = 7).noteOwner)
    }
}
