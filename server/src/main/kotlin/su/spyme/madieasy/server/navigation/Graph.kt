package su.spyme.madieasy.server.navigation

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Внутреннее представление графа навигации. Строится один раз при
 * старте сервера и хранится в памяти как иммутабельная структура.
 * Сюда уже сведены данные из всех `graphs/<building>.json` и
 * `campus.json`: лестницы и лифты расщеплены на поэтажные инстансы,
 * нерабочие лифты вычеркнуты, межкорпусные skybridge-узлы
 * перепроверены на согласованность.
 */
class NavGraph(
    val buildings: List<BuildingMeta>,
    private val nodesById: Map<NodeId, Node>,
    private val edgesByNode: Map<NodeId, List<Edge>>,
    private val roomsBySearchKey: Map<String, Node>,
) {
    fun node(id: NodeId): Node? = nodesById[id]

    fun edgesFrom(id: NodeId): List<Edge> = edgesByNode[id] ?: emptyList()

    fun allNodes(): Collection<Node> = nodesById.values

    private val entriesByRoom: Map<NodeId, List<NodeId>> =
        nodesById.values.filter { it.entryOf != null }.groupBy({ it.entryOf!! }, { it.id })

    /** Узел кабинета и все его дополнительные двери — точки, где маршрут может начаться или закончиться. */
    fun entrancesOf(id: NodeId): List<NodeId> = listOf(id) + entriesByRoom[id].orEmpty()

    /**
     * Возвращает все узлы-кабинеты — для поиска по имени в
     * `NavigationService.search`.
     */
    fun rooms(): List<Node> = nodesById.values.filter { it.kind == NodeKind.ROOM }

    /** Полезные точки известных категорий: точки poi-* и помещения с категорией (туалет, гардероб). */
    val pois: List<Node> = nodesById.values.filter { (it.kind == NodeKind.POI || it.kind == NodeKind.ROOM) && PoiCategory.byId(it.category) != null }

    /**
     * Поиск по нормализованной строке (canonicalName или alias).
     * Заполняется в DataLoader из `aliases.json` и каноничных имён
     * кабинетов.
     */
    fun findBySearchKey(key: String): Node? = roomsBySearchKey[key]

    /** Весь индекс имён: нормализованное имя или синоним → узел. */
    fun searchKeys(): Map<String, Node> = roomsBySearchKey
}

typealias NodeId = String

/** Имена в `@SerialName` — значения `kind` в graphs/&#42;.json и campus.json. */
@Serializable
enum class NodeKind {
    @SerialName("room") ROOM,
    @SerialName("junction") JUNCTION,
    @SerialName("stairs") STAIRS,
    @SerialName("elevator") ELEVATOR,
    @SerialName("entrance") ENTRANCE,
    @SerialName("bridge") BRIDGE,

    /** Полезная точка (туалет, автомат, банкомат): категория — в [Node.category]. */
    @SerialName("poi") POI,

    /** Точка двора: в campus.json она `junction`, тип ей ставит DataLoader. */
    YARD_JUNCTION,
}

@Serializable
enum class EdgeKind {
    @SerialName("corridor") CORRIDOR,
    @SerialName("skybridge") SKYBRIDGE,
    @SerialName("outdoor") OUTDOOR,
    @SerialName("stairs") STAIRS,
    @SerialName("elevator") ELEVATOR,
}

/**
 * Узел графа. `x`/`y` — координаты в системе своего SVG-плана: для
 * room/junction/stairs/elevator/entrance/bridge — пиксели плана
 * этажа корпуса; для yard-junction — координаты двора (campus).
 *
 * У узлов `entrance` и `bridge` плана и двора **разные** — на плане
 * этажа дверь стоит в одном месте, на схеме двора (или campus.svg)
 * — в другом. Дополнительные `campusX`/`campusY` хранят координаты
 * этих узлов в кампусной системе; используются при сборке линии
 * маршрута на campus-слое.
 *
 * `floor` обязателен для room/junction/entrance/bridge. У stairs и
 * elevator до расщепления он `null`, после расщепления — конкретный
 * этаж этого инстанса.
 *
 * `canonicalName` / `displayName` заполняются только у узлов-кабинетов
 * и используются в ответах API и поиске.
 *
 * `entryOf` — у дополнительной двери кабинета: id кабинета, в который
 * через неё входят. Маршрут к кабинету и от него идёт через ближайшую дверь.
 */
data class Node(
    val id: NodeId,
    val kind: NodeKind,
    val building: String?,
    val floor: Int?,
    val x: Double,
    val y: Double,
    val campusX: Double? = null,
    val campusY: Double? = null,
    val canonicalName: String? = null,
    val displayName: String? = null,
    val isMain: Boolean = false,
    val entryOf: NodeId? = null,
    val roomType: String? = null,
    val restroomType: String? = null,
    val closed: Boolean = false,
    /** false — помещение есть в каталоге, но его вход ещё не подтверждён. */
    val navigation: Boolean = true,
    /** У полезной точки — id из [PoiCategory]. */
    val category: String? = null,
)

/**
 * Двунаправленное ребро. `weight` — уже посчитанная стоимость для A*
 * (длина в метрах, помноженная на множитель типа). Длина в чистом
 * виде хранится в `lengthMeters` — пригождается для агрегата
 * `totalMeters` в ответе.
 */
data class Edge(
    val a: NodeId,
    val b: NodeId,
    val kind: EdgeKind,
    val lengthMeters: Double,
    val weight: Double,
    /** Ребро проходится только от `a` к `b` — лифт, который возит лишь вверх. */
    val oneWay: Boolean = false,
) {
    fun other(id: NodeId): NodeId = if (id == a) b else a

    fun passableFrom(id: NodeId): Boolean = !oneWay || id == a
}

/**
 * Корпус из `buildings.json`. `pxPerMeter` нужен эвристике A* для
 * перевода пиксельных расстояний в метры; в каталог /buildings он не
 * уходит — там [su.spyme.madieasy.server.navigation.model.BuildingInfo].
 */
@Serializable
data class BuildingMeta(
    val id: String,
    val name: String,
    val shortName: String,
    val pxPerMeter: Double = 1.0,
    val floors: List<FloorMeta>,
    val entrances: List<EntranceMeta>,
)

@Serializable
data class FloorMeta(
    val num: Int,
    val name: String,
)

@Serializable
data class EntranceMeta(
    val id: String,
    val displayName: String,
    val isMain: Boolean = false,
)
