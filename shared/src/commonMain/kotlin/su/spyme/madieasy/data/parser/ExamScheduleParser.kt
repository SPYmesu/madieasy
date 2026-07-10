package su.spyme.madieasy.data.parser

import com.fleeksoft.ksoup.Ksoup
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import su.spyme.madieasy.data.model.Exam
import su.spyme.madieasy.data.model.ExamScheduleState

object ExamScheduleParser {

    private val NOT_YET_REGEX = Regex("""(\d{2})-(\d{2})-(\d{4})""")

    /**
     * @param teacherLayout экзамены преподавателя (tab=4) имеют другой
     *   порядок колонок — `[Группа, Дата, Аудитория, Дисциплина]` против
     *   `[Дисциплина, Дата, Аудитория, Преподаватель]` у группы.
     */
    fun parse(html: String, teacherLayout: Boolean = false): ExamScheduleState {
        val text = html.trim()
        if (text.isEmpty()) return ExamScheduleState.NoData

        if (text.contains("информация будет доступна", ignoreCase = true)) {
            val date = parseAvailableFrom(text)
            return if (date != null) ExamScheduleState.NotYet(date) else ExamScheduleState.NoData
        }

        if (text.contains("информация не найдена", ignoreCase = true)) {
            return ExamScheduleState.NoData
        }

        val doc = Ksoup.parse(html)
        val table = doc.select("table.timetable").firstOrNull()
            ?: return ExamScheduleState.NoData

        val exams = mutableListOf<Exam>()
        for (row in table.select("tr")) {
            // Строка-заголовок таблицы использует <th> — её пропускаем.
            if (row.select("th").isNotEmpty()) continue
            val cells = row.select("td")
            if (cells.size < 4) continue
            // У группы: [дисциплина, дата, ауд, препод]; у препода:
            // [группа, дата, ауд, дисциплина] — в поле teacher кладём группу.
            val subject = (if (teacherLayout) cells[3] else cells[0]).text().trim()
            val dateTimeText = cells[1].text().trim()
            val room = cells[2].text().trim()
            val teacher = (if (teacherLayout) cells[0] else cells[3]).text()
                .trim().replace(Regex("\\s+"), " ")
            if (subject.isEmpty()) continue
            val dt = parseDateTime(dateTimeText) ?: continue
            exams.add(Exam(subject = subject, dateTime = dt, room = room, teacher = teacher))
        }
        return if (exams.isEmpty()) ExamScheduleState.NoData
        else ExamScheduleState.Ready(exams.sortedBy { it.dateTime })
    }

    private fun parseAvailableFrom(text: String): LocalDate? {
        val match = NOT_YET_REGEX.find(text) ?: return null
        val day = match.groupValues[1].toIntOrNull() ?: return null
        val month = match.groupValues[2].toIntOrNull() ?: return null
        val year = match.groupValues[3].toIntOrNull() ?: return null
        return runCatching { LocalDate(year, month, day) }.getOrNull()
    }

    // Формат «06-06-2026 10:00».
    private fun parseDateTime(text: String): LocalDateTime? {
        val parts = text.split(" ").map { it.trim() }.filter { it.isNotEmpty() }
        if (parts.size < 2) return null
        val dateParts = parts[0].split("-")
        val timeParts = parts[1].split(":")
        if (dateParts.size != 3 || timeParts.size != 2) return null
        val day = dateParts[0].toIntOrNull() ?: return null
        val month = dateParts[1].toIntOrNull() ?: return null
        val year = dateParts[2].toIntOrNull() ?: return null
        val hour = timeParts[0].toIntOrNull() ?: return null
        val minute = timeParts[1].toIntOrNull() ?: return null
        return runCatching { LocalDateTime(year, month, day, hour, minute) }.getOrNull()
    }
}
