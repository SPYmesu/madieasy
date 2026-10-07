package su.spyme.madieasy.data.model

import kotlinx.serialization.Serializable

@Serializable
enum class WeekType {
    NUMERATOR,
    DENOMINATOR,
    UNKNOWN
}

@Serializable
enum class LessonType {
    LECTURE,
    PRACTICE,
    LAB,
    OTHER,
    EXAM
}

@Serializable
enum class Frequency {
    WEEKLY,
    NUMERATOR,
    DENOMINATOR,
    NUMERATOR_MONTHLY,
    DENOMINATOR_MONTHLY,
    OTHER
}

/** Идёт ли пара с этой периодичностью в неделю [weekType]; при неизвестной неделе — да. */
fun Frequency.occursIn(weekType: WeekType): Boolean = when (this) {
    Frequency.NUMERATOR, Frequency.NUMERATOR_MONTHLY -> weekType != WeekType.DENOMINATOR
    Frequency.DENOMINATOR, Frequency.DENOMINATOR_MONTHLY -> weekType != WeekType.NUMERATOR
    Frequency.WEEKLY, Frequency.OTHER -> true
}

@Serializable
data class Lesson(
    val time: String,
    val subject: String,
    val type: LessonType,
    val frequency: Frequency,
    val room: String,
    val teacher: String
)

@Serializable
data class DaySchedule(
    val dayOfWeek: String,
    val lessons: List<Lesson>
)

@Serializable
data class WeekSchedule(
    val days: List<DaySchedule>
)

@Serializable
data class CachedSchedule(
    val group: Group,
    val schedule: WeekSchedule,
    val cachedAt: Long
)
