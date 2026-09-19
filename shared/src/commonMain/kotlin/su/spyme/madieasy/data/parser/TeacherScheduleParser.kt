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
        var currentRawLessons = mutableListOf<RawTeacherLesson>()

        for (row in doc.select("tr")) {
            val dayHeader = row.select("th[colspan]")
            if (dayHeader.isNotEmpty()) {
                val dayText = dayHeader.text().trim()
                if (dayText.isNotEmpty() && isDayOfWeek(dayText)) {
                    if (currentDay.isNotEmpty() && currentRawLessons.isNotEmpty()) {
                        days.add(TeacherDaySchedule(currentDay, mergeGroups(currentRawLessons)))
                    }
                    currentDay = dayText
                    currentRawLessons = mutableListOf()
                }
                continue
            }

            val cells = row.select("td")
            if (cells.size >= 6 && cells[0].select("b").isNotEmpty()) continue

            if (cells.size >= 6) {
                val time = cells[0].text().trim()
                val group = cells[1].text().trim()
                val subject = cells[2].text().trim()
                val type = parseLessonType(cells[3].text().trim())
                val frequency = parseFrequency(cells[4].text().trim())
                val room = cells[5].text().trim()
                if (subject.isNotEmpty()) {
                    currentRawLessons.add(RawTeacherLesson(time, group, subject, type, frequency, room))
                }
            }
        }

        if (currentDay.isNotEmpty() && currentRawLessons.isNotEmpty()) {
            days.add(TeacherDaySchedule(currentDay, mergeGroups(currentRawLessons)))
        }

        return if (days.isEmpty()) null else TeacherSchedule(days)
    }

    private data class RawTeacherLesson(
        val time: String,
        val group: String,
        val subject: String,
        val type: LessonType,
        val frequency: Frequency,
        val room: String
    )

    private fun mergeGroups(raw: List<RawTeacherLesson>): List<TeacherLesson> {
        // Склеиваем одинаковые занятия — по (время, предмет, тип, частота,
        // аудитория), а групп в результате может оказаться несколько.
        // Например, у преподавателя одновременно лекция у потока из 3 групп.
        data class Key(val time: String, val subject: String, val type: LessonType, val frequency: Frequency, val room: String)

        val grouped = linkedMapOf<Key, MutableList<String>>()
        for (r in raw) {
            val key = Key(r.time, r.subject, r.type, r.frequency, r.room)
            grouped.getOrPut(key) { mutableListOf() }.also {
                if (r.group.isNotEmpty()) it.add(r.group)
            }
        }
        return grouped.map { (key, groups) ->
            TeacherLesson(
                time = key.time,
                groups = groups.distinct(),
                subject = key.subject,
                type = key.type,
                frequency = key.frequency,
                room = key.room
            )
        }
    }

    private fun isDayOfWeek(text: String): Boolean {
        val days = listOf("понедельник", "вторник", "среда", "четверг", "пятница", "суббота", "воскресенье")
        return days.any { text.lowercase().contains(it) }
    }

    private fun parseLessonType(text: String): LessonType {
        val lower = text.lowercase()
        return when {
            lower.contains("лекц") -> LessonType.LECTURE
            lower.contains("практ") || lower.contains("семинар") -> LessonType.PRACTICE
            lower.contains("лаборат") -> LessonType.LAB
            else -> LessonType.OTHER
        }
    }

    private fun parseFrequency(text: String): Frequency {
        val lower = text.lowercase()
        return when {
            lower.contains("еженедельно") -> Frequency.WEEKLY
            lower.contains("числ") && lower.contains("месяц") -> Frequency.NUMERATOR_MONTHLY
            lower.contains("знам") && lower.contains("месяц") -> Frequency.DENOMINATOR_MONTHLY
            lower.contains("числ") -> Frequency.NUMERATOR
            lower.contains("знам") -> Frequency.DENOMINATOR
            else -> Frequency.OTHER
        }
    }
}
