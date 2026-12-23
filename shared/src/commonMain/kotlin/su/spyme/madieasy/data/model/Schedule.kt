package su.spyme.madieasy.data.model

import kotlinx.datetime.LocalDate
import kotlinx.datetime.isoDayNumber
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

/** Занятие на весь день из блока МАДИ «Полнодневные занятия»: «День самостоятельной работы» и т. п. */
@Serializable
data class AllDayActivity(
    val title: String,
    val frequency: Frequency
)

@Serializable
data class DaySchedule(
    val dayOfWeek: String,
    val lessons: List<Lesson>,
    val allDay: List<AllDayActivity> = emptyList()
)

@Serializable
data class WeekSchedule(
    val days: List<DaySchedule>
)

/** Учебные дни недели с понедельника — так, как МАДИ пишет их в заголовках дней расписания. */
val WEEKDAY_NAMES = listOf("понедельник", "вторник", "среда", "четверг", "пятница", "суббота")

/** День расписания, на который приходится [date]; в воскресенье — `null`. */
fun WeekSchedule.dayFor(date: LocalDate): DaySchedule? {
    val name = WEEKDAY_NAMES.getOrNull(date.dayOfWeek.isoDayNumber - 1) ?: return null
    return days.find { it.dayOfWeek.lowercase().contains(name) }
}

/** Пары дня [date], которые идут в неделю [weekType]. */
fun WeekSchedule.lessonsOn(date: LocalDate, weekType: WeekType): List<Lesson> =
    dayFor(date)?.lessons.orEmpty().filter { it.frequency.occursIn(weekType) }

/** Занятия на весь день [date], которые идут в неделю [weekType]. */
fun WeekSchedule.allDayOn(date: LocalDate, weekType: WeekType): List<AllDayActivity> =
    dayFor(date)?.allDay.orEmpty().filter { it.frequency.occursIn(weekType) }

/** Начало и конец пары в минутах от полуночи из «09:00 - 10:30»; разделитель — дефис или тире. */
fun lessonMinutes(time: String): Pair<Int, Int>? {
    val parts = time.split("-", "–", "—").map { it.trim() }
    if (parts.size != 2) return null
    fun toMin(t: String): Int? {
        val hm = t.split(":")
        if (hm.size != 2) return null
        return (hm[0].trim().toIntOrNull() ?: return null) * 60 +
            (hm[1].trim().toIntOrNull() ?: return null)
    }
    val s = toMin(parts[0]) ?: return null
    val e = toMin(parts[1]) ?: return null
    return s to e
}

@Serializable
data class CachedSchedule(
    val group: Group,
    val schedule: WeekSchedule,
    val cachedAt: Long
) {
    /** Расписание группы [other]: её узнаём по имени, id МАДИ меняет и отдаёт прежний другой. */
    fun isOf(other: Group?) = other != null && group.name == other.name
}
