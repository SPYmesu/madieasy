package su.spyme.madieasy.server.navigation.model

import kotlinx.serialization.Serializable

/**
 * Результат резолва имени кабинета в стабильный идентификатор узла графа.
 * Возвращается в ответах `/api/navigation/route` (поля `from`, `to`) и
 * `/api/navigation/search`.
 *
 * `canonicalName` — то, как кабинет принято писать в расписании
 * (например, "302н" для нового корпуса). `displayName` — для UI.
 * `matched` — фрагмент исходной строки, по которому сматчился алиас;
 * полезен только в результатах поиска.
 */
@Serializable
data class NavRoom(
    val id: String,
    val displayName: String,
    val canonicalName: String,
    val building: String,
    val floor: Int,
    val matched: String? = null,
    /** Полезная точка — её категория (`wc-m`, `food`…); у кабинета нет. */
    val category: String? = null,
    /** Тип помещения из `room-types.json` (`lab`, `office`…); клиент сам решает, что показать. */
    val kind: String? = null,
    /** Подразделение, которому принадлежит помещение. */
    val unit: String? = null,
)

/** Запись `room-types.json` по кабинету. */
@Serializable
data class RoomType(val kind: String, val unit: String? = null)
