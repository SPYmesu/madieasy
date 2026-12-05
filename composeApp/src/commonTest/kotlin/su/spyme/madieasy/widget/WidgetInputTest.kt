package su.spyme.madieasy.widget

import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import su.spyme.madieasy.data.model.DaySchedule
import su.spyme.madieasy.data.model.Frequency
import su.spyme.madieasy.data.model.Lesson
import su.spyme.madieasy.data.model.LessonType
import su.spyme.madieasy.data.model.WeekSchedule
import su.spyme.madieasy.data.model.WeekType
import su.spyme.madieasy.ui.strings.stringsRu
import kotlin.test.Test
import kotlin.test.assertEquals

class WidgetInputTest {

    private fun lesson(time: String, subject: String) =
        Lesson(time, subject, LessonType.LECTURE, Frequency.WEEKLY, "214", "")

    // Пары в понедельник и среду, вторник пустой. 2026-10-12 — понедельник.
    private val input = WidgetInput(
        schedule = WeekSchedule(
            listOf(
                DaySchedule("Понедельник", listOf(lesson("09:00 - 10:30", "Матан"), lesson("10:40 - 12:10", "Физика"))),
                DaySchedule("Среда", listOf(lesson("13:00 - 14:30", "Химия"))),
            )
        ),
        calendar = null,
        exams = emptyList(),
        weekType = { WeekType.UNKNOWN },
        strings = stringsRu(),
        tz = TimeZone.UTC,
    )

    private fun at(day: Int, hour: Int, minute: Int) =
        LocalDateTime(2026, 10, day, hour, minute).toInstant(TimeZone.UTC)

    @Test
    fun `в фокусе идущая пара, в перерыве — следующая`() {
        val during = input.entryAt(at(12, 9, 30))
        assertEquals(0, during.focus)
        assertEquals(true, during.ongoing)

        val gap = input.entryAt(at(12, 10, 35))
        assertEquals(1, gap.focus)
        assertEquals(false, gap.ongoing)
    }

    @Test
    fun `час после пар держит сегодня, потом — следующий учебный день через пустой`() {
        assertEquals("Пары закончились", input.entryAt(at(12, 12, 40)).message)

        val next = input.entryAt(at(12, 13, 30))
        assertEquals("Ср, 14 октября", next.day)
        assertEquals("Химия", next.lessons[next.focus].subject)
    }

    @Test
    fun `timeline меняется ровно на границах пар и не повторяется`() {
        val entries = input.timeline(at(12, 8, 0), days = 1)
        // Во вторник в полночь среда становится «завтра» — это тоже смена картинки.
        assertEquals(
            listOf(at(12, 9, 0), at(12, 10, 30), at(12, 10, 40), at(12, 12, 10), at(12, 13, 10), at(13, 0, 0))
                .map { it.toEpochMilliseconds() },
            entries.drop(1).map { it.at },
        )
    }

    @Test
    fun `ассистент – пара на момент, следующая и день без пар`() {
        assertEquals("Матан", input.lessonAt(at(12, 9, 30))?.subject)
        // Вторник пустой: «во вторник в 13» – ближайшая, в среду.
        assertEquals("Химия", input.lessonAt(at(13, 13, 0))?.subject)
        // Идущую пару «следующая» пропускает.
        assertEquals("Физика", input.nextLesson(at(12, 9, 30))?.subject)

        val tuesday = input.dayAt(LocalDate(2026, 10, 13))
        assertEquals(emptyList(), tuesday.lessons)
        assertEquals(stringsRu().noLessons, tuesday.message)
        assertEquals(listOf("Матан", "Физика"), input.dayAt(LocalDate(2026, 10, 12)).lessons.map { it.subject })
    }
}
