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
