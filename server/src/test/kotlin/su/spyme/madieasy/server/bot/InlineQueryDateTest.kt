package su.spyme.madieasy.server.bot

import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals

class InlineQueryDateTest {

    // Четверг.
    private val today = LocalDate(2026, 10, 15)

    private fun parse(q: String, on: LocalDate = today) = parseInlineQuery(q, on)

    @Test
    fun `дата в конце запроса в разных форматах`() {
        val oct24 = InlineQuery("1бИТСн3", LocalDate(2026, 10, 24))
        for (q in listOf(
            "1бИТСн3 24.10", "1бИТСн3 24/10", "1бИТСн3 24.10.2026", "1бИТСн3 24.10.26",
            "1бИТСн3 24 октября", "1бИТСн3 24 окт", "1бИТСн3 24 окт.", "1бИТСн3 24 Октябрь", "1бИТСн3 на 24.10",
        )) assertEquals(oct24, parse(q), q)
        assertEquals(LocalDate(2027, 3, 2), parse("1ЗА1 2 марта").date)
        assertEquals(LocalDate(2027, 5, 9), parse("1ЗА1 9 мая").date)
    }

    @Test
    fun `слова-дни считаются от сегодня`() {
        assertEquals(InlineQuery("1ЗА1", today), parse("1ЗА1 сегодня"))
        assertEquals(LocalDate(2026, 10, 17), parse("1ЗА1 послезавтра").date)
        assertEquals(InlineQuery("1ЗА1", LocalDate(2026, 10, 16)), parse("1ЗА1 в пятницу"))
        assertEquals(today, parse("1ЗА1 чт").date)
        assertEquals(LocalDate(2026, 10, 19), parse("1ЗА1 пн").date)
    }

    @Test
    fun `без года прошедшая дата — следующий год, недавняя — этот`() {
        assertEquals(LocalDate(2027, 1, 15), parse("1ЗА1 15.01", LocalDate(2026, 12, 20)).date)
        assertEquals(LocalDate(2026, 10, 10), parse("1ЗА1 10.10").date)
    }

    @Test
    fun `не дата — запрос целиком остаётся именем группы`() {
        for (q in listOf("2бИТСн 3", "1бИТСн3", "3 ЗбУТП", "1бИТСн3 32.10", "1ЗА1 29.02.2027")) {
            assertEquals(InlineQuery(q, null), parse(q), q)
        }
    }
}
