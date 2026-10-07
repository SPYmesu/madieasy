package su.spyme.madieasy.data.parser

import com.fleeksoft.ksoup.Ksoup
import su.spyme.madieasy.data.model.*

object TeacherScheduleParser {

    fun parseTeacherList(html: String): List<Teacher> {
        val doc = Ksoup.parse(html)
        return doc.select("select#prepChoose option").mapNotNull { opt ->
            val id = opt.attr("value").toIntOrNull() ?: return@mapNotNull null
            if (id <= 0) return@mapNotNull null
            val name = opt.text().trim().replace(Regex("\\s+"), " ")
            if (name.isEmpty()) return@mapNotNull null
            Teacher(id, name)
        }
    }

    /**
     * Текущие год и семестр из той же формы, что и список преподавателей.
     * Без них `tableFiller` отвечает «информация не найдена», а сам подставить
     * текущий семестр сайт не умеет — только пометить его в форме.
     */
    fun parseCurrentTerm(html: String): AcademicTerm {
        val doc = Ksoup.parse(html)
        val year = doc.selectFirst("select#year_sel option[selected]")?.attr("value")?.toIntOrNull()
        val sem = doc.selectFirst("input[name=semno][checked]")?.attr("value")?.toIntOrNull()
        return AcademicTerm(
            yearId = year ?: error("В форме выбора преподавателя нет текущего учебного года"),
            semNo = sem ?: error("В форме выбора преподавателя нет текущего семестра"),
        )
    }

    fun parseSchedule(html: String): TeacherSchedule? {
        val text = html.trim()
        if (text.isEmpty() || text.contains("информация не найдена", ignoreCase = true)) return null

        val doc = Ksoup.parse(html)
        val days = mutableListOf<TeacherDaySchedule>()
        var currentDay = ""
        var currentLessons = mutableListOf<TeacherLesson>()

        for (row in doc.select("tr")) {
            val dayHeader = row.select("th[colspan]")
            if (dayHeader.isNotEmpty()) {
                val dayText = dayHeader.text().trim()
                if (dayText.isNotEmpty() && ScheduleParser.isDayOfWeek(dayText)) {
                    if (currentDay.isNotEmpty() && currentLessons.isNotEmpty()) {
                        days.add(TeacherDaySchedule(currentDay, mergeGroups(currentLessons)))
                    }
                    currentDay = dayText
                    currentLessons = mutableListOf()
                }
                continue
            }

            val cells = row.select("td")
            if (cells.size >= 6 && cells[0].select("b").isNotEmpty()) continue

            if (cells.size >= 6) {
                val time = cells[0].text().trim()
                val group = cells[1].text().trim()
                val subject = cells[2].text().trim()
                val type = ScheduleParser.parseLessonType(cells[3].text().trim())
                val frequency = ScheduleParser.parseFrequency(cells[4].text().trim())
                val room = cells[5].text().trim()
                if (subject.isNotEmpty()) {
                    currentLessons.add(TeacherLesson(time, listOfNotNull(group.ifEmpty { null }), subject, type, frequency, room))
                }
            }
        }

        if (currentDay.isNotEmpty() && currentLessons.isNotEmpty()) {
            days.add(TeacherDaySchedule(currentDay, mergeGroups(currentLessons)))
        }

        return if (days.isEmpty()) null else TeacherSchedule(days)
    }

    // Склеиваем одинаковые занятия — по (время, предмет, тип, частота,
    // аудитория), а групп в результате может оказаться несколько.
    // Например, у преподавателя одновременно лекция у потока из 3 групп.
    private fun mergeGroups(raw: List<TeacherLesson>): List<TeacherLesson> =
        raw.groupBy { it.copy(groups = emptyList()) }
            .map { (key, lessons) -> key.copy(groups = lessons.flatMap { it.groups }.distinct()) }
}
