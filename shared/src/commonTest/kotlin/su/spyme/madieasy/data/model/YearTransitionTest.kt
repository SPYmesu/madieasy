package su.spyme.madieasy.data.model

import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertIs
import kotlin.test.assertNull

class YearTransitionTest {

    @Test
    fun `выпуск не объявляется, пока список групп не загружен`() {
        val calendar = AcademicCalendar(
            meta = CalendarMeta("", "", "2025-2026", "", 1, null, null),
            holidays = emptyList(),
            semesters = listOf(SemesterSchedule(2, listOf(AcademicActivity(LocalDate(2026, 6, 1), LocalDate(2026, 6, 30), ActivityType.EXAM_SESSION, "")))),
        )
        val own = Group(1, "1бИТС1")
        fun prompt(groups: List<Group>) = YearTransitionDetector.detect(LocalDate(2026, 7, 10), own, calendar, groups, null)

        assertNull(prompt(emptyList()))
        assertIs<YearTransitionPrompt.NextCourse>(prompt(listOf(own, Group(2, "2бИТС1"))))
        assertIs<YearTransitionPrompt.Graduation>(prompt(listOf(own)))
    }
}
