package su.spyme.madieasy.server.navigation.model

import kotlinx.serialization.Serializable
import su.spyme.madieasy.server.navigation.EntranceMeta
import su.spyme.madieasy.server.navigation.FloorMeta

/**
 * Каталог корпуса для ответа `/api/navigation/buildings`.
 * Содержит минимум для UI выбора этажа / входа.
 */
@Serializable
data class BuildingInfo(
    val id: String,
    val name: String,
    val shortName: String,
    val floors: List<FloorMeta>,
    val entrances: List<EntranceMeta>,
)
