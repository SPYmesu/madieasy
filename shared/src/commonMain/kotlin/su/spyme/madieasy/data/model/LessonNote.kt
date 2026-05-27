package su.spyme.madieasy.data.model

import kotlinx.serialization.Serializable

@Serializable
data class LessonNote(
    val subject: String,
    val dayOfWeek: Int,
    val text: String,
    val updatedAt: Long
)
