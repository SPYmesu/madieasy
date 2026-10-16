package su.spyme.madieasy.data.model

import kotlinx.serialization.Serializable

/**
 * Строка рейтинга. Равное число пользователей — одно место, следующее идёт
 * без пропуска (5, 5, 6). [devices] — сколько из них с ПК, Android и iOS;
 * есть только у групп.
 */
@Serializable
data class RatingEntry(
    val name: String,
    val users: Int,
    val place: Int,
    val devices: Map<String, Int>? = null,
)

/**
 * Ответ `/api/ratings`. [groups], [devices] и [sources] — null, когда
 * статистика недоступна; донатеры от неё не зависят и есть всегда.
 */
@Serializable
data class Ratings(
    val days: Int,
    val groups: List<RatingEntry>? = null,
    val devices: List<RatingEntry>? = null,
    val sources: List<RatingEntry>? = null,
    val donors: List<String> = emptyList(),
)
