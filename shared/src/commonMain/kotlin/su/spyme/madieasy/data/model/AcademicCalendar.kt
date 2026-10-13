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

/** Период графика для подписи «сейчас занятия, до …» / «дальше сессия с …». */
data class AcademicPeriod(val activity: AcademicActivity, val isNow: Boolean)

private val PERIOD_TYPES = setOf(
    ActivityType.THEORY, ActivityType.EXAM_SESSION, ActivityType.VACATION,
    ActivityType.INTERNSHIP_PRODUCTION, ActivityType.INTERNSHIP_ACADEMIC,
)

/**
 * Что идёт по графику на [today], а если ничего — что начнётся следующим.
 * Это главное в графике: стандарт и форма обучения студенту не нужны каждый день.
 * Посреди семестра, по которому МАДИ не выложил интервалов, — ничего: следующий
 * период там уже в другом семестре, и «дальше занятия с …» звучало бы как «пар нет».
 */
/** Сессия по графику, которая идёт на [today], иначе ближайшая следующая. */
fun AcademicCalendar.examSession(today: LocalDate): DateRange? =
    semesters.flatMap { it.activities }
        .filter { it.type == ActivityType.EXAM_SESSION && it.end != null && it.end >= today }
        .minByOrNull { it.start }
        ?.let { DateRange(it.start, it.end!!) }

fun AcademicCalendar.currentPeriod(today: LocalDate): AcademicPeriod? {
    val periods = semesters.flatMap { it.activities }.filter { it.type in PERIOD_TYPES && it.end != null }
    periods.firstOrNull { today in it.start..it.end!! }?.let { return AcademicPeriod(it, isNow = true) }
    if (DayStatusResolver.inSemesterWithoutRanges(today, this)) return null
    val next = periods.filter { it.start > today }.minByOrNull { it.start }
    // Ближайший семестр без интервалов: занятия там идут с его начала, раньше любого найденного периода.
    val bareStart = DayStatusResolver.semesterStarts(this)
        .firstOrNull { it > today && DayStatusResolver.inSemesterWithoutRanges(it, this) }
    if (bareStart != null && (next == null || bareStart < next.start)) {
        return AcademicPeriod(AcademicActivity(bareStart, null, ActivityType.THEORY, ""), isNow = false)
    }
    return next?.let { AcademicPeriod(it, isNow = false) }
}
