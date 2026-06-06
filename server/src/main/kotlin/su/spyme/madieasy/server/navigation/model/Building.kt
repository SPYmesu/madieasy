package su.spyme.madieasy.server.navigation.model

import kotlinx.serialization.Serializable

/**
 * Каталог корпуса для ответа `/api/navigation/buildings`.
 * Содержит минимум для UI выбора этажа / входа.
 */
@Serializable
data class BuildingInfo(
    val id: String,
    val name: String,
    val shortName: String,
    val floors: List<FloorInfo>,
    val entrances: List<EntranceInfo>,
)

@Serializable
data class FloorInfo(
    val num: Int,
    val name: String,
)

@Serializable
data class EntranceInfo(
    val id: String,
    val displayName: String,
    val isMain: Boolean,
)
