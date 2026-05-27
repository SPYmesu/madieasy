package su.spyme.madieasy.data.parser

import com.fleeksoft.ksoup.Ksoup
import com.fleeksoft.ksoup.nodes.Element
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import su.spyme.madieasy.data.model.*

object ScheduleParser {

    fun parseWeekType(json: String): WeekType {
        return try {
            val obj = Json.parseToJsonElement(json).jsonObject
            val value = obj["aaData"]?.jsonArray?.firstOrNull()?.jsonPrimitive?.content
            when (value?.lowercase()) {
                "ч" -> WeekType.NUMERATOR
                "з" -> WeekType.DENOMINATOR
                else -> WeekType.UNKNOWN
            }
        } catch (_: Exception) {
            WeekType.UNKNOWN
        }
    }

    fun parseGroups(html: String): List<Group> {
        val doc = Ksoup.parse(html)
        return doc.select("li[value]").map { li ->
            Group(
                id = li.attr("value").toIntOrNull() ?: 0,
                name = li.text().trim()
            )
        }.filter { it.id > 0 }
    }

    fun parseSchedule(html: String): WeekSchedule {
        val doc = Ksoup.parse(html)
        val days = mutableListOf<DaySchedule>()
        var currentDay = ""
        var currentLessons = mutableListOf<Lesson>()

        val rows = doc.select("tr")
        for (row in rows) {
            val dayHeader = row.select("th[colspan]")
            if (dayHeader.isNotEmpty()) {
                val dayText = dayHeader.text().trim()
                if (dayText.isNotEmpty() && isDayOfWeek(dayText)) {
                    if (currentDay.isNotEmpty() && currentLessons.isNotEmpty()) {
                        days.add(DaySchedule(currentDay, currentLessons.toList()))
                    }
                    currentDay = dayText
                    currentLessons = mutableListOf()
                }
                continue
            }

            val cells = row.select("td")
            // Пропускаем строки заголовка таблицы — в первой ячейке стоит
            // <b>, например "Время занятий".
            if (cells.size >= 6 && cells[0].select("b").isNotEmpty()) {
                continue
            }
            if (cells.size >= 6) {
                val lesson = Lesson(
                    time = cells[0].text().trim(),
                    subject = cells[1].text().trim(),
                    type = parseLessonType(cells[2].text().trim()),
                    frequency = parseFrequency(cells[3].text().trim()),
                    room = cells[4].text().trim(),
                    teacher = cells[5].text().trim()
                )
                if (lesson.subject.isNotEmpty()) {
                    currentLessons.add(lesson)
                }
            }
        }

        if (currentDay.isNotEmpty() && currentLessons.isNotEmpty()) {
            days.add(DaySchedule(currentDay, currentLessons.toList()))
        }

        return WeekSchedule(days)
    }

    private fun isDayOfWeek(text: String): Boolean {
        val days = listOf(
            "понедельник", "вторник", "среда", "четверг",
            "пятница", "суббота", "воскресенье"
        )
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
