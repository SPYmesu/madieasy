package su.spyme.madieasy.data.model

import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ZaochIndexTest {

    @Test
    fun academic_year_turns_on_first_of_september() {
        assertEquals(2025, academicYearStart(LocalDate(2026, 8, 31)))
        assertEquals(2026, academicYearStart(LocalDate(2026, 9, 1)))
        assertEquals(2026, academicYearStart(LocalDate(2027, 1, 15)))
    }

    @Test
    fun section_year_wins_over_index_year() {
        val index = ZaochIndex(
            year = "2025 - 2026",
            sections = mapOf(
                "17" to ZaochSectionInfo(year = "2026 - 2027"),
                "18" to ZaochSectionInfo(year = "2025 - 2026"),
                "15" to ZaochSectionInfo(),
            ),
        )
        val october = LocalDate(2026, 10, 9)
        assertFalse(index.isStale("17", october))
        assertTrue(index.isStale("18", october))
        // Секция без своего года берёт общий.
        assertTrue(index.isStale("15", october))
        // Летом прошлогодний индекс ещё актуален.
        assertFalse(index.isStale("18", LocalDate(2026, 7, 1)))
    }

    @Test
    fun unknown_year_is_not_stale() {
        assertFalse(ZaochIndex().isStale("17", LocalDate(2026, 10, 9)))
        assertFalse(ZaochIndex(year = "—").isStale("17", LocalDate(2026, 10, 9)))
    }
}
