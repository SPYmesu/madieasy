package su.spyme.madieasy.data.model

import kotlinx.datetime.LocalDate
import kotlinx.serialization.Serializable

@Serializable
enum class EducationLevel(val id: Int) {
    BACHELOR(2),
    SPECIALIST(5),
    MASTER(8),
    SECONDARY(3);

    companion object {
        fun fromId(id: Int): EducationLevel? = entries.firstOrNull { it.id == id }
    }
}

@Serializable
enum class StudyForm(val id: Int) {
    DAY(1),
    EVENING(2);

    companion object {
        fun fromId(id: Int): StudyForm? = entries.firstOrNull { it.id == id }
    }
}

@Serializable
data class AcademicYearOption(val id: Int, val displayName: String)

@Serializable
data class SpecialtyOption(val id: Int, val displayName: String)

@Serializable
data class CalendarSelectors(
    val years: List<AcademicYearOption>,
    val forms: List<StudyForm>,
    val specialties: List<SpecialtyOption>,
    val courses: List<Int>
)

@Serializable
data class CalendarSelection(
    val levelId: Int,
    val yearId: Int,
    val formId: Int,
    val specialtyId: Int,
    val courseNo: Int
)

@Serializable
enum class ActivityType {
    SEMESTER_START,
    THEORY,
    EXAM_SESSION,
    INTERNSHIP_PRODUCTION,
    INTERNSHIP_ACADEMIC,
    VACATION,
    OTHER
}

@Serializable
data class DateRange(
    val start: LocalDate,
    val end: LocalDate
) {
    operator fun contains(date: LocalDate): Boolean = date in start..end
}

@Serializable
data class AcademicActivity(
    val start: LocalDate,
    val end: LocalDate?,
    val type: ActivityType,
    val rawTitle: String
)

@Serializable
data class SemesterSchedule(
    val number: Int,
    val activities: List<AcademicActivity>
)

@Serializable
data class CalendarMeta(
    val standard: String,
    val level: String,
    val year: String,
    val form: String,
    val course: Int,
    val semester1Start: LocalDate?,
    val semester2Start: LocalDate?
)

@Serializable
data class AcademicCalendar(
    val meta: CalendarMeta,
    val holidays: List<DateRange>,
    val semesters: List<SemesterSchedule>
)

@Serializable
data class CachedCalendar(
    val selection: CalendarSelection,
    val calendar: AcademicCalendar,
    val cachedAt: Long
)
