package su.spyme.madieasy.data.model

import kotlinx.serialization.Serializable

@Serializable
data class NotificationSettings(
    val firstLessonEnabled: Boolean = false,
    val firstLessonMinutes: Int = 30,
    val afterGapEnabled: Boolean = false,
    val afterGapMinutes: Int = 10
)
