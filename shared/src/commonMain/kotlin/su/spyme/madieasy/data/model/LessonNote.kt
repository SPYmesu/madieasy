package su.spyme.madieasy.data.model

import kotlinx.datetime.LocalDate
import kotlinx.datetime.isoDayNumber
import kotlinx.serialization.Serializable

@Serializable
data class LessonNote(
    val subject: String,
    val dayOfWeek: Int,
    val text: String,
    val updatedAt: Long,
    /** Чьё расписание: [noteOwner] группы или преподавателя. Пусто — заметка старше привязки. */
    val owner: String = "",
    /** Дата «только в этот день» (ISO). Пусто — каждую неделю. */
    val date: String = "",
) {
    /** Две заметки с одним ключом — одна и та же заметка. */
    fun sameSlot(other: LessonNote) = owner == other.owner && subject == other.subject &&
        dayOfWeek == other.dayOfWeek && date == other.date
}

/** Ключ владельца заметок: без него заметка одной группы всплывала у любой другой. */
val ScheduleSubject.noteOwner: String get() = when (this) {
    is ScheduleSubject.FullTimeGroup -> "g:$id"
    is ScheduleSubject.ExtramuralGroup -> "z:$name"
    is ScheduleSubject.Teacher -> fullTimeId?.let { "t:$it" } ?: "tz:$extramuralKey"
}

/** Заметка к паре в этот день; разовая важнее еженедельной. */
fun List<LessonNote>.noteFor(owner: String, subject: String, date: LocalDate): LessonNote? =
    filter {
        it.owner == owner && it.subject == subject && it.dayOfWeek == date.dayOfWeek.isoDayNumber &&
            (it.date.isEmpty() || it.date == date.toString())
    }.maxByOrNull { it.date.isNotEmpty() }
