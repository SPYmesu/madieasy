package su.spyme.madieasy.data.model

import kotlin.test.Test
import kotlin.test.assertEquals

class FrequencyTest {

    @Test
    fun pairGoesOnlyInItsWeek() {
        val shown = Frequency.entries.associateWith { f ->
            WeekType.entries.filter { f.occursIn(it) }.toSet()
        }
        val all = WeekType.entries.toSet()
        val num = setOf(WeekType.NUMERATOR, WeekType.UNKNOWN)
        val den = setOf(WeekType.DENOMINATOR, WeekType.UNKNOWN)
        assertEquals(
            mapOf(
                Frequency.WEEKLY to all,
                Frequency.NUMERATOR to num,
                Frequency.DENOMINATOR to den,
                Frequency.NUMERATOR_MONTHLY to num,
                Frequency.DENOMINATOR_MONTHLY to den,
                Frequency.OTHER to all,
            ),
            shown,
        )
    }
}
