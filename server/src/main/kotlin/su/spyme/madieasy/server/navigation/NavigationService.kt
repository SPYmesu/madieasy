package su.spyme.madieasy.server.navigation

import org.slf4j.LoggerFactory
import org.slf4j.MDC
import su.spyme.madieasy.server.navigation.model.BuildingInfo
import su.spyme.madieasy.server.navigation.model.EntranceInfo
import su.spyme.madieasy.server.navigation.model.FloorInfo
import su.spyme.madieasy.server.navigation.model.NavRoom
import su.spyme.madieasy.server.navigation.model.RouteResponse
import su.spyme.madieasy.server.navigation.model.Step
import java.io.File
import kotlin.math.roundToInt

// Имя логгера специально совпадает с тем, что использует EventsRoute,
// чтобы дашборды Grafana ловили и клиентские, и серверные события
// одним и тем же селектором `{logger="AppEvents"}`.
private val telemetryLog = LoggerFactory.getLogger("AppEvents")

/**
 * Точка входа для HTTP-роутов. Объединяет загруженный граф, резолвер
 * имён и поиск пути в одну операцию: «по строкам from/to отдай
 * `RouteResponse` или внятную ошибку».
 */
class NavigationService(
    val graph: NavGraph,
    private val resolver: AliasResolver,
    private val pathfinder: Pathfinder,
) {

    companion object {
        fun fromDirectory(dir: File): NavigationService = wrap(DataLoader.fromDirectory(dir))
        fun fromClasspath(basePath: String): NavigationService = wrap(DataLoader.fromClasspath(basePath))
        fun fromData(data: NavData): NavigationService = wrap(data)

        private fun wrap(data: NavData): NavigationService {
            val resolver = AliasResolver(data.graph)
            val pathfinder = Pathfinder(data.graph)
            return NavigationService(data.graph, resolver, pathfinder)
        }
    }

    /** Каталог корпусов для UI выбора этажа / входа. */
    fun buildings(): List<BuildingInfo> = graph.buildings.map { b ->
        BuildingInfo(
            id = b.id,
            name = b.name,
            shortName = b.shortName,
            floors = b.floors.map { FloorInfo(it.num, it.name) },
            entrances = b.entrances.map { EntranceInfo(it.id, it.displayName, it.isMain) },
        )
    }

    /**
     * Поиск по подстроке для автоподсказки. Ранжирование: точное
     * совпадение → префиксное → подстрока. На большом графе можно
     * заменить на trie, но при ~10k кабинетов хватает линейного
     * прохода.
     */
    fun search(q: String, limit: Int = 10): List<NavRoom> {
        val needle = normalize(q)
        if (needle.isEmpty()) return emptyList()

        val rooms = graph.rooms()
        val exact = mutableListOf<NavRoom>()
        val prefix = mutableListOf<NavRoom>()
        val contains = mutableListOf<NavRoom>()

        for (room in rooms) {
            val haystacks = listOfNotNull(
                room.canonicalName?.let(::normalize),
                room.displayName?.let(::normalize),
            )
            val match = haystacks.firstOrNull { it.contains(needle) } ?: continue
            val nav = room.toNavRoom(matched = needle)
            when {
                haystacks.any { it == needle } -> exact += nav
                haystacks.any { it.startsWith(needle) } -> prefix += nav
                else -> contains += nav
            }
        }

        return (exact + prefix + contains).take(limit)
    }

    /**
     * Главный метод. Резолвит обе точки, ищет путь, превращает узлы
     * в шаги и polyline. Возвращает [RouteOutcome] вместо исключений
     * — у эндпоинта своя проекция в HTTP-коды.
     */
    fun route(from: String, to: String, accessible: Boolean = false): RouteOutcome {
        val fromOut = resolver.resolve(from)
        val toOut = resolver.resolve(to)

        when (fromOut) {
            is AliasResolver.Outcome.Unresolved -> {
                logResolveFailure("nav_unresolved", "from", from, expectedId = null)
                return RouteOutcome.InvalidRoom("from", from)
            }
            is AliasResolver.Outcome.PatternMatchedButMissing -> {
                logResolveFailure("nav_pattern_match_no_graph", "from", from, expectedId = fromOut.expectedId)
                return RouteOutcome.PatternMissing("from", from, fromOut.expectedId)
            }
            is AliasResolver.Outcome.Found -> {}
        }
        when (toOut) {
            is AliasResolver.Outcome.Unresolved -> {
                logResolveFailure("nav_unresolved", "to", to, expectedId = null)
                return RouteOutcome.InvalidRoom("to", to)
            }
            is AliasResolver.Outcome.PatternMatchedButMissing -> {
                logResolveFailure("nav_pattern_match_no_graph", "to", to, expectedId = toOut.expectedId)
                return RouteOutcome.PatternMissing("to", to, toOut.expectedId)
            }
            is AliasResolver.Outcome.Found -> {}
        }

        val fromNode = (fromOut as AliasResolver.Outcome.Found).node
        val toNode = (toOut as AliasResolver.Outcome.Found).node

        val path = pathfinder.findPath(fromNode.id, toNode.id)
            ?: return RouteOutcome.NoPath

        return RouteOutcome.Success(buildResponse(fromNode, toNode, path))
    }

    private fun buildResponse(fromNode: Node, toNode: Node, path: PathResult): RouteResponse {
        val totalMeters = path.edges.sumOf { it.lengthMeters }
        val etaSeconds = path.totalCost
        val etaMinutes = (etaSeconds / 60.0).roundToInt().coerceAtLeast(1)

        val steps = buildSteps(path)
        val polyline = buildPolyline(path)

        return RouteResponse(
            from = fromNode.toNavRoom(),
            to = toNode.toNavRoom(),
            totalMeters = totalMeters.roundToInt(),
            etaMinutes = etaMinutes,
            steps = steps,
            polylineByFloor = polyline,
        )
    }

    private fun buildSteps(path: PathResult): List<Step> {
        if (path.nodes.isEmpty()) return emptyList()
        val result = mutableListOf<Step>()
        val first = graph.node(path.nodes.first()) ?: return emptyList()
        result += Step(
            kind = "start",
            node = first.id,
            building = first.building,
            floor = first.floor,
        )

        // Группируем подряд идущие walk-рёбра одного слоя в один шаг,
        // чтобы клиент не получал «5 микро-шагов по коридору».
        var pendingWalkTarget: NodeId? = null
        var pendingWalkLength = 0.0
        var pendingWalkBuilding: String? = null
        var pendingWalkFloor: Int? = null
        var pendingWalkOutdoor: Boolean? = null

        fun flushWalk() {
            if (pendingWalkTarget == null) return
            result += Step(
                kind = "walk",
                to = pendingWalkTarget,
                building = pendingWalkBuilding,
                floor = pendingWalkFloor,
                lengthM = (pendingWalkLength * 10).roundToInt() / 10.0,
                outdoor = pendingWalkOutdoor,
            )
            pendingWalkTarget = null
            pendingWalkLength = 0.0
            pendingWalkBuilding = null
            pendingWalkFloor = null
            pendingWalkOutdoor = null
        }

        for ((i, edge) in path.edges.withIndex()) {
            val toNode = graph.node(path.nodes[i + 1]) ?: continue
            when (edge.kind) {
                EdgeKind.CORRIDOR, EdgeKind.SKYBRIDGE, EdgeKind.OUTDOOR -> {
                    val outdoor = edge.kind == EdgeKind.OUTDOOR
                    // Если меняется этаж/корпус/тип (улица/в помещении) —
                    // фиксируем накопленный walk и начинаем новый.
                    if (pendingWalkTarget != null && (
                            pendingWalkBuilding != toNode.building ||
                                pendingWalkFloor != toNode.floor ||
                                pendingWalkOutdoor != outdoor
                            )
                    ) {
                        flushWalk()
                    }
                    pendingWalkTarget = toNode.id
                    pendingWalkLength += edge.lengthMeters
                    pendingWalkBuilding = toNode.building
                    pendingWalkFloor = toNode.floor
                    pendingWalkOutdoor = if (outdoor) true else null
                }
                EdgeKind.STAIRS, EdgeKind.ELEVATOR -> {
                    flushWalk()
                    val fromNode = graph.node(path.nodes[i]) ?: continue
                    val fFrom = fromNode.floor ?: continue
                    val fTo = toNode.floor ?: continue
                    val direction = if (fTo > fFrom) "up" else "down"
                    val nodeBase = fromNode.id.substringBefore(':')
                    result += Step(
                        kind = if (edge.kind == EdgeKind.STAIRS) "stairs" else "elevator",
                        node = nodeBase,
                        building = fromNode.building,
                        fromFloor = fFrom,
                        toFloor = fTo,
                        direction = direction,
                    )
                }
            }
        }
        flushWalk()

        val last = graph.node(path.nodes.last()) ?: return result
        result += Step(kind = "arrive", node = last.id)
        return result
    }

    private fun buildPolyline(path: PathResult): Map<String, List<List<Double>>> {
        if (path.nodes.isEmpty()) return emptyMap()
        val result = HashMap<String, MutableList<List<Double>>>()

        fun add(key: String, x: Double, y: Double) {
            val pts = result.getOrPut(key) { mutableListOf() }
            // Не дублируем подряд идущие одинаковые точки — это
            // случается на границе двух слоёв, когда один узел
            // пишется и туда, и сюда.
            val last = pts.lastOrNull()
            if (last == null || last[0] != x || last[1] != y) {
                pts += listOf(x, y)
            }
        }

        val nodes = path.nodes.mapNotNull { graph.node(it) }
        for ((idx, node) in nodes.withIndex()) {
            val ownLayer = layerOf(node)
            add(ownLayer, node.x, node.y)

            val next = nodes.getOrNull(idx + 1) ?: continue
            val nextLayer = layerOf(next)
            if (ownLayer != nextLayer) {
                // Граница слоёв — дублируем точки границы. На каждом
                // слое узел имеет «свою» пару координат: внутренняя
                // (x/y) для интерьера, кампусная (campusX/Y) для двора.
                val (boundaryX, boundaryY) = projectOnto(node, nextLayer)
                add(nextLayer, boundaryX, boundaryY)
                val (nextBoundaryX, nextBoundaryY) = projectOnto(next, ownLayer)
                add(ownLayer, nextBoundaryX, nextBoundaryY)
            }
        }

        return result
    }

    private fun layerOf(node: Node): String =
        if (node.building != null && node.floor != null && node.kind != NodeKind.YARD_JUNCTION) {
            "${node.building}:${node.floor}"
        } else {
            "campus"
        }

    private fun projectOnto(node: Node, layer: String): Pair<Double, Double> {
        // На campus используем кампусные координаты, если они заданы;
        // иначе оставляем основные (это случай узла, которого нет в
        // кампусной схеме).
        if (layer == "campus" && node.campusX != null && node.campusY != null) {
            return node.campusX to node.campusY
        }
        return node.x to node.y
    }

    /**
     * Пишет событие неудачного резолва в Loki в том же формате, что и
     * клиентские события: `kind=event`, `app=server`, `name=<...>`,
     * extra-поля (`navFrom` / `navTo` / `navExpectedId`) — через MDC,
     * чтобы Loki разложил их как top-level json-поля.
     */
    private fun logResolveFailure(eventName: String, slot: String, input: String, expectedId: NodeId?) {
        val fields = buildMap {
            put("kind", "event")
            put("app", "server")
            put("name", eventName)
            if (slot == "from") put("navFrom", input) else put("navTo", input)
            if (expectedId != null) put("navExpectedId", expectedId)
        }
        val previous = HashMap<String, String?>(fields.size)
        try {
            for ((k, v) in fields) {
                previous[k] = MDC.get(k)
                MDC.put(k, v)
            }
            telemetryLog.info(eventName)
        } finally {
            for ((k, old) in previous) {
                if (old == null) MDC.remove(k) else MDC.put(k, old)
            }
        }
    }

    private fun Node.toNavRoom(matched: String? = null): NavRoom = NavRoom(
        id = id,
        displayName = displayName ?: canonicalName ?: id,
        canonicalName = canonicalName ?: id,
        building = building ?: "",
        floor = floor ?: 0,
        matched = matched,
    )
}

/**
 * Результат вызова `route(...)`. HTTP-слой переводит каждый вариант
 * в свой код и тело.
 */
sealed interface RouteOutcome {
    data class Success(val response: RouteResponse) : RouteOutcome
    data class InvalidRoom(val unresolved: String, val input: String) : RouteOutcome
    data class PatternMissing(
        val unresolved: String,
        val input: String,
        val expectedId: NodeId,
    ) : RouteOutcome
    data object NoPath : RouteOutcome
}
