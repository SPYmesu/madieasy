package su.spyme.madieasy.data.model

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SearchMatchTest {

    @Test
    fun groupWithSpacesCaseAndWrongLayout() {
        assertTrue(searchMatches("2бИВТ1", "2 бивт1"))
        assertTrue(searchMatches("2бИВТ1", "2,bdn1"))
        assertFalse(searchMatches("2бИВТ1", "2бивт2"))
    }

    @Test
    fun teacherByFullNameYoAndDots() {
        assertTrue(searchMatches("Фурсов С.Б.", "фурсов сергей"))
        assertTrue(searchMatches("Фурсов С.Б.", "Фурсов С Б"))
        assertTrue(searchMatches("Королёв А.А.", "королев"))
        assertFalse(searchMatches("Фурсов С.Б.", "фурсов андрей"))
    }
}
