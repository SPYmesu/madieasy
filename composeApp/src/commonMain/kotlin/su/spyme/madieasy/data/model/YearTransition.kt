package su.spyme.madieasy.data.model

import kotlinx.datetime.LocalDate
import su.spyme.madieasy.data.parser.GroupNameParser

sealed class YearTransitionPrompt {
    /** Suggest moving the user to the same group on the next course. */
    data class NextCourse(
        val currentGroup: Group,
        val nextGroup: Group,
        val academicYear: String
    ) : YearTransitionPrompt()

    /** No next course found — celebrate graduation. */
    data class Graduation(
        val currentGroup: Group,
        val academicYear: String
    ) : YearTransitionPrompt()
}

object YearTransitionDetector {

    /**
     * Returns a prompt if the academic year stored in [calendar] has ended
     * (last activity end date is in the past) and the user hasn't dismissed it
     * for this year yet.
     */
    fun detect(
        today: LocalDate,
        currentGroup: Group?,
        calendar: AcademicCalendar?,
        allGroups: List<Group>,
        lastSeenYear: String?
    ): YearTransitionPrompt? {
        if (currentGroup == null || calendar == null) return null
        if (calendar.meta.year.isNotEmpty() && calendar.meta.year == lastSeenYear) return null

        // Latest end date of all "study" activities (theory, exams, internships).
        // Vacation is excluded so that the prompt doesn't appear during the break
        // unless every actual class/exam/internship is over.
        val lastStudyEnd = calendar.semesters
            .flatMap { it.activities }
            .filter { it.type != ActivityType.VACATION && it.type != ActivityType.SEMESTER_START }
            .mapNotNull { it.end ?: it.start }
            .maxOrNull() ?: return null

        if (today <= lastStudyEnd) return null

        val info = GroupNameParser.parse(currentGroup.name) ?: return null
        // Build candidate name by replacing the leading course digit(s)
        val nextName = currentGroup.name.replaceFirst(
            Regex("^${info.course}"),
            (info.course + 1).toString()
        )
        val nextGroup = allGroups.firstOrNull { it.name == nextName }

        return if (nextGroup != null) {
            YearTransitionPrompt.NextCourse(
                currentGroup = currentGroup,
                nextGroup = nextGroup,
                academicYear = calendar.meta.year
            )
        } else {
            YearTransitionPrompt.Graduation(
                currentGroup = currentGroup,
                academicYear = calendar.meta.year
            )
        }
    }
}
