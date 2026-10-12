package su.spyme.madieasy.data.model

import kotlinx.serialization.Serializable

@Serializable
data class LessonPin(
    val weekStartEpochDays: Int,
    val dayOfWeekIso: Int,
    val timeSlot: String,
    val pinnedSubject: String,
    /** Чьё расписание: [noteOwner] группы или преподавателя. Пусто — пин старше привязки. */
    val owner: String = "",
)

/** Пины расписания [owner]: пин другой группы закреплял бы чужие пары в том же слоте. */
fun List<LessonPin>.ownedBy(owner: String) = filter { it.owner == owner }

/** Пины без владельца — из версий до привязки к группе — отданы [owner], как заметки. */
fun List<LessonPin>.claimedBy(owner: String) = map { if (it.owner.isEmpty()) it.copy(owner = owner) else it }
