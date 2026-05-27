package su.spyme.madieasy.data.model

import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate

sealed class DayStatus {
    object Regular : DayStatus()
    object Weekend : DayStatus()
    data class Holiday(val rangeText: String) : DayStatus()
    data class Vacation(val rawTitle: String) : DayStatus()
    data class Internship(val rawTitle: String) : DayStatus()
    object ExamSession : DayStatus()
    object NotInSemester : DayStatus()
}

object DayStatusResolver {

    fun resolve(date: LocalDate, calendar: AcademicCalendar?): DayStatus {
        if (date.dayOfWeek == DayOfWeek.SUNDAY) return DayStatus.Weekend
        if (calendar == null) return DayStatus.Regular

        // Праздники имеют приоритет над всем остальным.
        val holiday = calendar.holidays.firstOrNull { date in it }
        if (holiday != null) {
            val text = if (holiday.start == holiday.end) {
                holiday.start.toString()
            } else {
                "${holiday.start} – ${holiday.end}"
            }
            return DayStatus.Holiday(text)
        }

        val activities = calendar.semesters.flatMap { it.activities }
            .filter { it.end != null }

        if (activities.isEmpty()) return DayStatus.Regular

        // Ищем учебную активность, в чей интервал попадает наша дата.
        val match = activities.firstOrNull { act ->
            val end = act.end ?: act.start
            date in act.start..end
        } ?: return DayStatus.NotInSemester

        return when (match.type) {
            ActivityType.EXAM_SESSION -> DayStatus.ExamSession
            ActivityType.VACATION -> DayStatus.Vacation(match.rawTitle)
            ActivityType.INTERNSHIP_PRODUCTION,
            ActivityType.INTERNSHIP_ACADEMIC -> DayStatus.Internship(match.rawTitle)
            ActivityType.THEORY -> DayStatus.Regular
            ActivityType.SEMESTER_START,
            ActivityType.OTHER -> DayStatus.Regular
        }
    }
}
