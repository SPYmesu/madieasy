package su.spyme.madieasy.data.model

import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.serialization.Serializable

@Serializable
data class Exam(
    val subject: String,
    val dateTime: LocalDateTime,
    val room: String,
    val teacher: String
) {
    val date: LocalDate get() = dateTime.date
}

@Serializable
sealed class ExamScheduleState {
    @Serializable
    data class Ready(val exams: List<Exam>) : ExamScheduleState()

    @Serializable
    data class NotYet(val availableFrom: LocalDate) : ExamScheduleState()

    @Serializable
    data object NoData : ExamScheduleState()

    /**
     * Впереди известные экзамены или день их публикации. «Нет данных» приходит и на заглушку техработ, и когда
     * группы нет в списке резервного сервера, поэтому при них ему не верим. Зеркало keepsKnownExams в webapp.
     */
    fun hasUpcoming(today: LocalDate): Boolean = when (this) {
        is Ready -> exams.any { it.date >= today }
        is NotYet -> availableFrom >= today
        NoData -> false
    }
}

@Serializable
data class CachedExamSchedule(
    val groupId: Int,
    val state: ExamScheduleState,
    val cachedAt: Long,
    /** null – записано версией без имени. */
    val groupName: String? = null,
) {
    /** Экзамены группы [other], как [CachedSchedule.isOf]. */
    fun isOf(other: Group?) = other != null && (groupName?.let { it == other.name } ?: (groupId == other.id))
}
