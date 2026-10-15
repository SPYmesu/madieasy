package su.spyme.madieasy.server.bot

import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import su.spyme.madieasy.data.model.AcademicActivity
import su.spyme.madieasy.data.model.AcademicCalendar
import su.spyme.madieasy.data.model.ActivityType
import su.spyme.madieasy.data.model.CalendarMeta
import su.spyme.madieasy.data.model.DayStatus
import su.spyme.madieasy.data.model.Exam
import su.spyme.madieasy.data.model.ExamScheduleState
import su.spyme.madieasy.data.model.SemesterSchedule
import kotlin.test.Test
import kotlin.test.assertEquals

class FullTimeCardsTest {

    // Понедельник; сессия с 12 по 31 января.
    private val today = LocalDate(2026, 1, 12)
    private val days = listOf(today to "today", LocalDate(2026, 1, 13) to "tomorrow")

    private val calendar = AcademicCalendar(
        meta = CalendarMeta("3++", "Бакалавриат", "2025 - 2026", "Дневная", 1, LocalDate(2025, 9, 1), LocalDate(2026, 2, 9)),
        holidays = emptyList(),
        semesters = listOf(SemesterSchedule(1, listOf(
            AcademicActivity(LocalDate(2025, 9, 1), LocalDate(2026, 1, 11), ActivityType.THEORY, "Теоретическое обучение"),
            AcademicActivity(LocalDate(2026, 1, 12), LocalDate(2026, 1, 31), ActivityType.EXAM_SESSION, "Экзаменационная сессия"),
        ))),
    )

    private fun exam(day: Int) = Exam("Предмет $day", LocalDateTime(2026, 1, day, 10, 0), "402", "")

    @Test
    fun `в сессию без даты — одна карточка на ближайший экзамен`() {
        val exams = ExamScheduleState.Ready(listOf(exam(20), exam(16), exam(5)))
        assertEquals(
            listOf(DayCard(LocalDate(2026, 1, 16), "exam", DayStatus.ExamSession)),
            fullTimeCards(days, dated = false, today, calendar, exams),
        )
    }

    @Test
    fun `экзаменов ещё нет — карточка сессии, все прошли — обычные дни`() {
        assertEquals(
            listOf(DayCard(today, "session", DayStatus.ExamSession)),
            fullTimeCards(days, dated = false, today, calendar, ExamScheduleState.NotYet(LocalDate(2026, 1, 5))),
        )
        assertEquals(
            listOf("today", "tomorrow"),
            fullTimeCards(days, dated = false, today, calendar, ExamScheduleState.Ready(listOf(exam(5)))).map { it.kind },
        )
    }

    @Test
    fun `с датой и вне сессии — дни как есть, с типом из графика`() {
        val dated = listOf(LocalDate(2026, 1, 9) to "d2026-01-09")
        assertEquals(
            listOf(DayCard(LocalDate(2026, 1, 9), "d2026-01-09", DayStatus.Regular)),
            fullTimeCards(dated, dated = true, today, calendar, null),
        )
        // Графика нет — ведём себя как раньше: обычные дни.
        assertEquals(
            days.map { (d, k) -> DayCard(d, k, DayStatus.Regular) },
            fullTimeCards(days, dated = false, today, null, null),
        )
    }
}
