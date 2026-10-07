package su.spyme.madieasy.data.parser

import com.fleeksoft.ksoup.Ksoup
import com.fleeksoft.ksoup.nodes.Document
import kotlinx.datetime.LocalDate
import su.spyme.madieasy.data.model.*

object CalendarParser {

    fun parseEducationLevels(html: String): List<EducationLevel> {
        val doc = Ksoup.parse(html)
        return doc.select("select#kvl_id option").mapNotNull { opt ->
            val value = opt.attr("value").toIntOrNull() ?: return@mapNotNull null
            if (value <= 0) return@mapNotNull null
            EducationLevel.fromId(value)
        }
    }

    fun parseSelectors(html: String): CalendarSelectors {
        val doc = Ksoup.parse(html)
        val courses = doc.select("select#kurs_sel option").mapNotNull { opt ->
            opt.attr("value").toIntOrNull()
        }
        return CalendarSelectors(parseYears(doc), parseForms(doc), parseSpecialties(doc), courses)
    }

    // Год, форма и специальность в формах календаря и учебного плана одинаковые.

    internal fun parseYears(doc: Document): List<AcademicYearOption> =
        doc.select("select#year_sel option").mapNotNull { opt ->
            val id = opt.attr("value").toIntOrNull() ?: return@mapNotNull null
            val display = opt.text().trim().ifEmpty { return@mapNotNull null }
            AcademicYearOption(id, display)
        }

    internal fun parseForms(doc: Document): List<StudyForm> =
        doc.select("select#forma_sel option").mapNotNull { opt ->
            val id = opt.attr("value").toIntOrNull() ?: return@mapNotNull null
            StudyForm.fromId(id)
        }

    internal fun parseSpecialties(doc: Document): List<SpecialtyOption> =
        doc.select("select#spec_sel option").mapNotNull { opt ->
            val id = opt.attr("value").toIntOrNull() ?: return@mapNotNull null
            if (id <= 0) return@mapNotNull null
            val display = opt.text().trim().ifEmpty { return@mapNotNull null }
            SpecialtyOption(id, display)
        }

    fun parseCalendar(html: String): AcademicCalendar? {
        val text = html.trim()
        if (text.contains("информация не найдена", ignoreCase = true)) return null

        val doc = Ksoup.parse(html)

        val meta = parseMeta(doc) ?: return null
        val holidays = parseHolidays(doc)
        val semesters = parseSemesters(doc)

        return AcademicCalendar(meta = meta, holidays = holidays, semesters = semesters)
    }

    private fun parseMeta(doc: Document): CalendarMeta? {
        val infoTable = doc.selectFirst("table#uch_info") ?: return null
        val rows = infoTable.select("tr")
        var standard = ""
        var level = ""
        var year = ""
        var form = ""
        var course = 0
        var sem1: LocalDate? = null
        var sem2: LocalDate? = null

        for (row in rows) {
            val th = row.selectFirst("th")?.text()?.trim().orEmpty()
            val td = row.selectFirst("td")?.text()?.trim().orEmpty()
            if (th.isEmpty() || td.isEmpty()) continue
            when {
                th.contains("Стандарт", ignoreCase = true) -> standard = td
                th.contains("Уровень", ignoreCase = true) -> level = td
                th.contains("Учебный год", ignoreCase = true) -> year = td
                th.contains("Форма", ignoreCase = true) -> form = td
                th.contains("Курс", ignoreCase = true) -> course = td.toIntOrNull() ?: 0
                th.contains("1 семестра", ignoreCase = true) ||
                    th.contains("1 семестр", ignoreCase = true) -> sem1 = parseDate(td)
                th.contains("2 семестра", ignoreCase = true) ||
                    th.contains("2 семестр", ignoreCase = true) -> sem2 = parseDate(td)
            }
        }

        return CalendarMeta(
            standard = standard,
            level = level,
            year = year,
            form = form,
            course = course,
            semester1Start = sem1,
            semester2Start = sem2
        )
    }

    private fun parseHolidays(doc: Document): List<DateRange> {
        val table = doc.selectFirst("table#holidays") ?: return emptyList()
        return table.select("tr").mapNotNull { row ->
            val td = row.selectFirst("td") ?: return@mapNotNull null
            parseDateOrRange(td.text().trim())
        }
    }

    private fun parseSemesters(doc: Document): List<SemesterSchedule> {
        // Берём все timetable-таблицы, кроме таблицы каникул.
        val tables = doc.select("table.timetable").filter { it.id() != "holidays" }
        val result = mutableListOf<SemesterSchedule>()

        for (table in tables) {
            var currentSem = 0
            var currentActivities = mutableListOf<AcademicActivity>()

            for (row in table.select("tr")) {
                // Заголовок семестра выглядит как <th colspan="3">N Семестр</th>.
                val semHeader = row.selectFirst("th[colspan]")
                if (semHeader != null) {
                    val text = semHeader.text().trim()
                    val match = Regex("""(\d+)\s*[Сс]еместр""").find(text)
                    if (match != null) {
                        if (currentSem != 0 && currentActivities.isNotEmpty()) {
                            result.add(SemesterSchedule(currentSem, currentActivities.toList()))
                        }
                        currentSem = match.groupValues[1].toInt()
                        currentActivities = mutableListOf()
                        continue
                    }
                    // Это другой заголовок («Полнодневные…» и т.п.) — пропускаем.
                    continue
                }

                val cells = row.select("td")
                if (cells.size < 3) continue
                // Подзаголовок столбцов внутри таблицы помечен <b> —
                // тоже мимо.
                if (cells[0].select("b").isNotEmpty()) continue

                val startStr = cells[0].text().trim()
                val endStr = cells[1].text().trim()
                val title = cells[2].text().trim()
                val start = parseDate(startStr) ?: continue
                val end = if (endStr == "--" || endStr.isEmpty()) null else parseDate(endStr)

                currentActivities.add(
                    AcademicActivity(
                        start = start,
                        end = end,
                        type = classifyActivity(title),
                        rawTitle = title
                    )
                )
            }
            if (currentSem != 0 && currentActivities.isNotEmpty()) {
                result.add(SemesterSchedule(currentSem, currentActivities.toList()))
            }
        }
        return result
    }

    private fun classifyActivity(title: String): ActivityType {
        val lower = title.lowercase()
        return when {
            lower.contains("начало") && lower.contains("семестр") -> ActivityType.SEMESTER_START
            lower.contains("теоретич") -> ActivityType.THEORY
            lower.contains("экзамен") || lower.contains("сесси") -> ActivityType.EXAM_SESSION
            lower.contains("производств") && lower.contains("практик") -> ActivityType.INTERNSHIP_PRODUCTION
            lower.contains("учебн") && lower.contains("практик") -> ActivityType.INTERNSHIP_ACADEMIC
            lower.contains("практик") -> ActivityType.INTERNSHIP_PRODUCTION
            lower.contains("каникул") -> ActivityType.VACATION
            else -> ActivityType.OTHER
        }
    }

    // Формат «DD-MM-YYYY».
    private fun parseDate(text: String): LocalDate? {
        val cleaned = text.trim()
        if (cleaned.isEmpty() || cleaned == "--") return null
        val parts = cleaned.split("-")
        if (parts.size != 3) return null
        val day = parts[0].toIntOrNull() ?: return null
        val month = parts[1].toIntOrNull() ?: return null
        val year = parts[2].toIntOrNull() ?: return null
        return runCatching { LocalDate(year, month, day) }.getOrNull()
    }

    // Формат «DD-MM-YYYY» или диапазон «DD-MM-YYYY - DD-MM-YYYY».
    private fun parseDateOrRange(text: String): DateRange? {
        val cleaned = text.trim()
        if (cleaned.isEmpty()) return null
        // Диапазон распознаём по разделителю « - » (с пробелами).
        val rangeParts = cleaned.split(Regex("\\s+-\\s+"))
        return if (rangeParts.size == 2) {
            val start = parseDate(rangeParts[0]) ?: return null
            val end = parseDate(rangeParts[1]) ?: return null
            DateRange(start, end)
        } else {
            val date = parseDate(cleaned) ?: return null
            DateRange(date, date)
        }
    }
}
