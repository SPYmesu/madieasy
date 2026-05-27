package su.spyme.madieasy.data.parser

import com.fleeksoft.ksoup.Ksoup
import su.spyme.madieasy.data.model.WeekCalendarEntry
import su.spyme.madieasy.data.model.WeekType

object WeekCalendarParser {

    fun parse(html: String): List<WeekCalendarEntry> {
        val doc = Ksoup.parse(html)
        val table = doc.selectFirst("table#calendar") ?: return emptyList()
        val rows = table.select("tr").filter { it.select("td").isNotEmpty() }

        val entries = mutableListOf<WeekCalendarEntry>()
        // Строки в таблице идут парами: сначала строка с датами, потом
        // строка с типами (числитель/знаменатель). Идём по две за раз.
        var i = 0
        while (i + 1 < rows.size) {
            val datesCells = rows[i].select("td")
            val typesCells = rows[i + 1].select("td")
            val count = minOf(datesCells.size, typesCells.size)

            for (j in 0 until count) {
                val dateText = datesCells[j].text().trim()
                val typeText = typesCells[j].text().trim()
                if (dateText.isEmpty() || typeText.isEmpty()) continue

                val isCurrent = datesCells[j].hasAttr("bgcolor") || typesCells[j].hasAttr("bgcolor")
                val type = when {
                    typeText.contains("Числитель", ignoreCase = true) -> WeekType.NUMERATOR
                    typeText.contains("Знаменатель", ignoreCase = true) -> WeekType.DENOMINATOR
                    else -> continue
                }

                val parsed = parseDateRange(dateText) ?: continue
                entries.add(
                    WeekCalendarEntry(
                        startDay = parsed.startDay,
                        startMonth = parsed.startMonth,
                        endDay = parsed.endDay,
                        endMonth = parsed.endMonth,
                        type = type,
                        isCurrent = isCurrent
                    )
                )
            }
            i += 2
        }
        return entries
    }

    private data class DateRangeParsed(val startDay: Int, val startMonth: Int, val endDay: Int, val endMonth: Int)

    // Возможные варианты: «01 - 06.09», «29.09 - 04.10», «29.12 - 03.01».
    private fun parseDateRange(text: String): DateRangeParsed? {
        val parts = text.split("-", "–", "—").map { it.trim() }
        if (parts.size != 2) return null

        val end = parseDayMonth(parts[1]) ?: return null
        val start = parseDayMonth(parts[0])
            ?: // Если слева просто «01» без месяца — берём месяц справа.
            parts[0].toIntOrNull()?.let { DayMonth(it, end.month) }
            ?: return null

        return DateRangeParsed(start.day, start.month, end.day, end.month)
    }

    private data class DayMonth(val day: Int, val month: Int)

    // Формат «06.09» либо просто «06».
    private fun parseDayMonth(s: String): DayMonth? {
        val dotParts = s.split(".")
        return when (dotParts.size) {
            2 -> {
                val day = dotParts[0].toIntOrNull() ?: return null
                val month = dotParts[1].toIntOrNull() ?: return null
                DayMonth(day, month)
            }
            else -> null
        }
    }
}
