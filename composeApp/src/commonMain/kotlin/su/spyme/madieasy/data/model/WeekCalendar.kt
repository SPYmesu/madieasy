package su.spyme.madieasy.data.model

import kotlinx.serialization.Serializable

@Serializable
data class WeekCalendarEntry(
    val startDay: Int,
    val startMonth: Int,
    val endDay: Int,
    val endMonth: Int,
    val type: WeekType,
    val isCurrent: Boolean
)
