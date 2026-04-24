package su.spyme.madieasy.data.parser

import su.spyme.madieasy.data.model.WeekType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class WeekCalendarParserTest {

    @Test
    fun parse_basic_calendar() {
        val html = """
            <table id="calendar">
                <tr>
                    <td>01 - 06.09</td>
                    <td>07 - 13.09</td>
                </tr>
                <tr>
                    <td>Числитель</td>
                    <td>Знаменатель</td>
                </tr>
            </table>
        """.trimIndent()

        val entries = WeekCalendarParser.parse(html)
        assertEquals(2, entries.size)

        val first = entries[0]
        assertEquals(1, first.startDay)
        assertEquals(9, first.startMonth)
        assertEquals(6, first.endDay)
        assertEquals(9, first.endMonth)
        assertEquals(WeekType.NUMERATOR, first.type)
        assertFalse(first.isCurrent)

        val second = entries[1]
        assertEquals(7, second.startDay)
        assertEquals(9, second.startMonth)
        assertEquals(13, second.endDay)
        assertEquals(9, second.endMonth)
        assertEquals(WeekType.DENOMINATOR, second.type)
    }

    @Test
    fun parse_cross_month_range() {
        val html = """
            <table id="calendar">
                <tr>
                    <td>29.09 - 04.10</td>
                </tr>
                <tr>
                    <td>Числитель</td>
                </tr>
            </table>
        """.trimIndent()

        val entries = WeekCalendarParser.parse(html)
        assertEquals(1, entries.size)
        assertEquals(29, entries[0].startDay)
        assertEquals(9, entries[0].startMonth)
        assertEquals(4, entries[0].endDay)
        assertEquals(10, entries[0].endMonth)
    }

    @Test
    fun parse_detects_current_week_by_bgcolor() {
        val html = """
            <table id="calendar">
                <tr>
                    <td bgcolor="#FFFFCC">15 - 20.09</td>
                </tr>
                <tr>
                    <td>Числитель</td>
                </tr>
            </table>
        """.trimIndent()

        val entries = WeekCalendarParser.parse(html)
        assertEquals(1, entries.size)
        assertTrue(entries[0].isCurrent)
    }

    @Test
    fun parse_empty_table() {
        val html = """<table id="calendar"></table>"""
        assertTrue(WeekCalendarParser.parse(html).isEmpty())
    }

    @Test
    fun parse_no_calendar_table() {
        val html = """<table id="other"><tr><td>data</td></tr></table>"""
        assertTrue(WeekCalendarParser.parse(html).isEmpty())
    }
}
