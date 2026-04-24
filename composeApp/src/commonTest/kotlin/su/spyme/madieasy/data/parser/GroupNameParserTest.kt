package su.spyme.madieasy.data.parser

import su.spyme.madieasy.data.model.EducationLevel
import su.spyme.madieasy.data.model.StudyForm
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class GroupNameParserTest {

    @Test
    fun parse_bachelor_day() {
        val info = GroupNameParser.parse("1бИТСн3")
        assertNotNull(info)
        assertEquals(1, info.course)
        assertEquals(StudyForm.DAY, info.form)
        assertEquals(EducationLevel.BACHELOR, info.level)
        assertEquals("бИТСн", info.specialtyCode)
    }

    @Test
    fun parse_bachelor_evening() {
        val info = GroupNameParser.parse("1ВбАСУн")
        assertNotNull(info)
        assertEquals(1, info.course)
        assertEquals(StudyForm.EVENING, info.form)
        assertEquals(EducationLevel.BACHELOR, info.level)
        assertEquals("бАСУн", info.specialtyCode)
    }

    @Test
    fun parse_master() {
        val info = GroupNameParser.parse("1мАТО")
        assertNotNull(info)
        assertEquals(1, info.course)
        assertEquals(StudyForm.DAY, info.form)
        assertEquals(EducationLevel.MASTER, info.level)
        assertEquals("мАТО", info.specialtyCode)
    }

    @Test
    fun parse_specialist() {
        val info = GroupNameParser.parse("3А1")
        assertNotNull(info)
        assertEquals(3, info.course)
        assertEquals(StudyForm.DAY, info.form)
        assertEquals(EducationLevel.SPECIALIST, info.level)
        assertEquals("А", info.specialtyCode)
    }

    @Test
    fun parse_returns_null_for_empty() {
        assertNull(GroupNameParser.parse(""))
        assertNull(GroupNameParser.parse("  "))
    }

    @Test
    fun parse_returns_null_for_no_digits() {
        assertNull(GroupNameParser.parse("бИТСн"))
    }

    @Test
    fun extractSpecialtyCode_standard_format() {
        val display = "Ст. 3++ - бИТСн - Информационные системы и технологии  ... (090302н)"
        assertEquals("бИТСн", GroupNameParser.extractSpecialtyCode(display))
    }

    @Test
    fun extractSpecialtyCode_no_separator() {
        assertNull(GroupNameParser.extractSpecialtyCode("SomethingWithoutSeparator"))
    }

    @Test
    fun parse_with_p_level() {
        val info = GroupNameParser.parse("2пСтр1")
        assertNotNull(info)
        assertEquals(EducationLevel.BACHELOR, info.level)
        assertEquals("пСтр", info.specialtyCode)
    }
}
