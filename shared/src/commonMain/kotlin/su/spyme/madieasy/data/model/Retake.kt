package su.spyme.madieasy.data.model

import kotlinx.serialization.Serializable

/**
 * Строка графика пересдач с сайта МАДИ (повторная промежуточная аттестация,
 * ликвидация задолженностей): по кафедрам, дисциплинам и группам.
 * [dates] — ISO `YYYY-MM-DD`; [teacher] бывает пустым — не во всех таблицах есть столбец.
 */
@Serializable
data class Retake(
    val kafedra: String,
    val discipline: String,
    val teacher: String = "",
    val groups: List<String> = emptyList(),
    val dates: List<String>,
    val time: String = "",
    val room: String = "",
    /** Заголовок публикации МАДИ, откуда строка: «Первая повторная промежуточная аттестация — …». */
    val source: String = "",
)
