package su.spyme.madieasy.data.model

import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.plus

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
        } ?: return if (inSemesterWithoutRanges(date, calendar)) {
            DayStatus.Regular
        } else {
            DayStatus.NotInSemester
        }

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

    /** Даты начала семестров: маркеры «Начало N-го семестра» и шапка графика, по возрастанию. */
    internal fun semesterStarts(calendar: AcademicCalendar): List<LocalDate> = (
        calendar.semesters.flatMap { sem ->
            sem.activities.filter { it.type == ActivityType.SEMESTER_START }.map { it.start }
        } + listOfNotNull(calendar.meta.semester1Start, calendar.meta.semester2Start)
    ).distinct().sorted()

    /**
     * По части специальностей МАДИ не выкладывает на семестр интервалов
     * теории и сессии: остаётся только маркер «Начало N-го семестра», а то и
     * вовсе одна дата начала в шапке графика. Расписание при этом уже
     * опубликовано. Такой семестр считается идущим от своего начала до
     * начала следующего: иначе он целиком выглядел бы как «вне семестра»,
     * хотя пары идут.
     */
    internal fun inSemesterWithoutRanges(date: LocalDate, calendar: AcademicCalendar): Boolean {
        val starts = semesterStarts(calendar)
        val start = starts.lastOrNull { it <= date } ?: return false
        // У последнего семестра следующего начала нет, поэтому его край —
        // начало следующего учебного года: сам маркер конца не задаёт.
        val nextYearStart = (calendar.meta.semester1Start ?: starts.first()).plus(1, DateTimeUnit.YEAR)
        val limit = starts.firstOrNull { it > start } ?: nextYearStart
        if (date >= limit) return false
        return calendar.semesters.flatMap { it.activities }
            .none { it.end != null && it.start >= start && it.start < limit }
    }
}
