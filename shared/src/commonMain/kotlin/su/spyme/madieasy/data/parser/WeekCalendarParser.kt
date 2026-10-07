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

                val type = when {
                    typeText.contains("Числитель", ignoreCase = true) -> WeekType.NUMERATOR
                    typeText.contains("Знаменатель", ignoreCase = true) -> WeekType.DENOMINATOR
                    else -> continue
                }

                entries += parseDateRange(dateText, type) ?: continue
            }
            i += 2
        }
        return entries
    }

    // Возможные варианты: «01 - 06.09», «29.09 - 04.10», «29.12 - 03.01».
    private fun parseDateRange(text: String, type: WeekType): WeekCalendarEntry? {
        val parts = text.split("-", "–", "—").map { it.trim() }
        if (parts.size != 2) return null

        val (endDay, endMonth) = parseDayMonth(parts[1]) ?: return null
        val (startDay, startMonth) = parseDayMonth(parts[0])
            ?: // Если слева просто «01» без месяца — берём месяц справа.
            parts[0].toIntOrNull()?.let { it to endMonth }
            ?: return null

        return WeekCalendarEntry(startDay, startMonth, endDay, endMonth, type)
    }

    // Формат «06.09» → день и месяц.
    private fun parseDayMonth(s: String): Pair<Int, Int>? {
        val dotParts = s.split(".")
        if (dotParts.size != 2) return null
        val day = dotParts[0].toIntOrNull() ?: return null
        val month = dotParts[1].toIntOrNull() ?: return null
        return day to month
    }
}
