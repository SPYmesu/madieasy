package su.spyme.madieasy.data.model

import kotlinx.datetime.LocalDate
import kotlinx.serialization.Serializable

/** Своё событие в дне расписания: «подойти к преподавателю» со временем и кабинетом. */
@Serializable
data class DayEvent(
    /** Момент создания — он же ключ: правка события оставляет его прежним. */
    val id: Long,
    /** Чьё расписание: [noteOwner] группы или преподавателя, как у заметок. */
    val owner: String,
    /** Дата (ISO). */
    val date: String,
    /** Время начала `HH:MM`. */
    val time: String,
    val text: String,
    val room: String = "",
)

/** События дня [date] в расписании [owner] по времени начала. */
fun List<DayEvent>.eventsFor(owner: String, date: LocalDate): List<DayEvent> =
    filter { it.owner == owner && it.date == date.toString() }.sortedBy { it.time }

/** Минуты от начала суток для [DayEvent.time]; `null`, если не разобралось. */
val DayEvent.startMinutes: Int? get() {
    val (h, m) = time.split(':').takeIf { it.size == 2 }?.map { it.toIntOrNull() } ?: return null
    return if (h != null && m != null && h in 0..23 && m in 0..59) h * 60 + m else null
}
