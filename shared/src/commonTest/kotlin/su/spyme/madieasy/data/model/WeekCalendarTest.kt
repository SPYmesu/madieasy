package su.spyme.madieasy.data.model

import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals

class WeekCalendarTest {

    private val num = WeekType.NUMERATOR
    private val den = WeekType.DENOMINATOR

    // Календарь МАДИ: недели идут с понедельника, интервалы бывают на стыке месяцев и лет.
    private val madi = listOf(
        WeekCalendarEntry(29, 9, 4, 10, num),
        WeekCalendarEntry(5, 10, 11, 10, den),
        WeekCalendarEntry(29, 12, 3, 1, num),
        WeekCalendarEntry(4, 1, 10, 1, den),
    )

    private fun type(date: LocalDate, today: LocalDate, current: WeekType, calendar: List<WeekCalendarEntry> = emptyList()) =
        weekTypeForDate(today, date, current, calendar)

    // Среда 14 октября 2026: понедельник этой недели — 12 октября.
    private val today = LocalDate(2026, 10, 14)

    @Test
    fun `календарь МАДИ важнее чередования, границы интервала включены`() {
        // Чередование от «сегодня — знаменатель» дало бы знаменатель, календарь говорит числитель.
        for (d in listOf(LocalDate(2026, 9, 29), LocalDate(2026, 10, 2), LocalDate(2026, 10, 4))) {
            assertEquals(num, type(d, LocalDate(2026, 10, 2), den, madi), "$d")
        }
        assertEquals(den, type(LocalDate(2026, 10, 5), LocalDate(2026, 10, 5), num, madi))
        assertEquals(den, type(LocalDate(2026, 10, 11), LocalDate(2026, 10, 11), num, madi))
    }

    @Test
    fun `интервал календаря через границу года`() {
        for (d in listOf(LocalDate(2026, 12, 29), LocalDate(2026, 12, 31), LocalDate(2027, 1, 2), LocalDate(2027, 1, 3))) {
            assertEquals(num, type(d, today, den, madi), "$d")
        }
        assertEquals(den, type(LocalDate(2027, 1, 4), today, num, madi))
    }

    @Test
    fun `дата вне календаря МАДИ считается чередованием от сегодняшней недели`() {
        // 28 сентября ни в одном интервале: недели 28.09 и 12.10 различаются на две недели — тот же тип.
        assertEquals(num, type(LocalDate(2026, 9, 28), today, num, madi))
    }

    @Test
    fun `чередование по понедельникам вперёд`() {
        assertEquals(num, type(LocalDate(2026, 10, 15), today, num), "та же неделя")
        assertEquals(den, type(LocalDate(2026, 10, 19), today, num), "через неделю")
        assertEquals(num, type(LocalDate(2026, 10, 26), today, num), "через две недели")
    }

    @Test
    fun `воскресенье относится к неделе, начавшейся в понедельник до него`() {
        assertEquals(num, type(LocalDate(2026, 10, 18), today, num), "воскресенье 18-го — неделя 12-го")
        assertEquals(den, type(LocalDate(2026, 10, 25), today, num), "воскресенье 25-го — неделя 19-го")
        // Сегодня тоже воскресенье: его неделя началась 12 октября, а не 19-го.
        assertEquals(num, type(LocalDate(2026, 10, 14), LocalDate(2026, 10, 18), num))
    }

    @Test
    fun `прошедшие даты чередуются так же, как будущие`() {
        assertEquals(den, type(LocalDate(2026, 10, 7), today, num), "неделей раньше")
        assertEquals(den, type(LocalDate(2026, 10, 11), today, num), "воскресенье недели раньше")
        assertEquals(num, type(LocalDate(2026, 9, 30), today, num), "двумя неделями раньше")
        assertEquals(den, type(LocalDate(2026, 9, 23), today, num), "тремя неделями раньше")
    }

    @Test
    fun `чередование через границу года`() {
        val newYearsEve = LocalDate(2026, 12, 30)
        assertEquals(den, type(LocalDate(2027, 1, 6), newYearsEve, num))
        assertEquals(num, type(LocalDate(2027, 1, 13), newYearsEve, num))
    }

    @Test
    fun `неизвестный тип текущей недели даёт неизвестный, но календарь МАДИ всё равно работает`() {
        assertEquals(WeekType.UNKNOWN, type(LocalDate(2026, 10, 19), today, WeekType.UNKNOWN))
        assertEquals(WeekType.UNKNOWN, type(today, today, WeekType.UNKNOWN))
        assertEquals(num, type(LocalDate(2026, 10, 2), today, WeekType.UNKNOWN, madi))
    }

    @Test
    fun `без сведений МАДИ неделя 1 сентября – числитель, счёт идёт до следующего сентября`() {
        // 1 сентября 2026 – вторник, понедельник этой недели – 31 августа, ещё прошлый учебный год.
        assertEquals(num, fallbackWeekType(LocalDate(2026, 9, 1)))
        assertEquals(num, fallbackWeekType(LocalDate(2026, 9, 6)))
        assertEquals(den, fallbackWeekType(LocalDate(2026, 9, 7)))
        assertEquals(num, fallbackWeekType(LocalDate(2026, 12, 24)))
        assertEquals(den, fallbackWeekType(LocalDate(2027, 1, 3)))
        assertEquals(num, fallbackWeekType(LocalDate(2027, 1, 4)))
        assertEquals(num, fallbackWeekType(LocalDate(2026, 8, 31)))
    }
}
