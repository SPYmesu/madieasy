package su.spyme.madieasy.server.navigation.model

import kotlinx.serialization.Serializable

/**
 * Ответ `/api/navigation/graph` — сеть коридоров одного этажа.
 *
 * Нужен режиму разбора маршрута в webapp: по нему видно, какие узлы
 * вообще есть на этаже, как они связаны и куда маршрут пойти не мог.
 * Координаты — в системе `viewBox` плана этого этажа, те же, что у
 * `polylineByFloor`.
 */
@Serializable
data class FloorGraph(
    val building: String,
    val floor: Int,
    /** Единиц плана в метре — чтобы показывать размеры в метрах. */
    val pxPerMeter: Double,
    val nodes: List<GraphNode>,
    val edges: List<GraphEdge>,
)

/**
 * `id` сквозного узла (лестница, лифт) приходит поэтажным экземпляром
 * `<id>:<этаж>` — ровно так он назван в рёбрах.
 */
@Serializable
data class GraphNode(
    val id: String,
    val kind: String,
    val x: Double,
    val y: Double,
    val displayName: String? = null,
    val isMain: Boolean = false,
)

@Serializable
data class GraphEdge(
    val a: String,
    val b: String,
    val kind: String,
    val lengthM: Double,
)
