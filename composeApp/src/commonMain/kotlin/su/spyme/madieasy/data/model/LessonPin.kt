package su.spyme.madieasy.data.model

import kotlinx.serialization.Serializable

@Serializable
data class LessonPin(
    val weekStartEpochDays: Int,
    val dayOfWeekIso: Int,
    val timeSlot: String,
    val pinnedSubject: String
)
