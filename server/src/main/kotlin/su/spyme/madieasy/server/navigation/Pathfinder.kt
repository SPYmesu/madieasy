package su.spyme.madieasy.server.navigation

import java.util.PriorityQueue
import kotlin.math.sqrt

/**
 * Поиск кратчайшего маршрута по [NavGraph]. Алгоритм — A*,
 * эвристика — евклидово расстояние в метрах (по `pxPerMeter` корпуса).
 *
 * Эвристика безопасна (admissible — никогда не переоценивает реальную
 * стоимость пути): между двумя точками в одном корпусе евклид ≤ путь
 * по коридорам, а множитель «коридор» в стоимости — 1.0. Если узлы
 * лежат в разных корпусах или в кампусном слое, эвристика обнуляется.
 * При межкорпусных переходах используется Dijkstra: короткий путь
 * может выйти из корпуса и вернуться в него.
 */
class Pathfinder(private val graph: NavGraph) {

    private val pxPerMeterByBuilding: Map<String, Double> =
        graph.buildings.associate { it.id to it.pxPerMeter }
    private val hasBridges = graph.allNodes().any { it.kind == NodeKind.BRIDGE }

    /** [avoid] — виды рёбер, которыми маршрут не пользуется (второй вариант «без лифта»). */
    fun findPath(from: NodeId, to: NodeId, avoid: Set<EdgeKind> = emptySet()): PathResult? {
        val fromNode = graph.node(from) ?: return null
        val toNode = graph.node(to) ?: return null
        if (fromNode.closed || toNode.closed || !fromNode.navigation || !toNode.navigation) return null
        if (from == to) return PathResult(listOf(from), emptyList(), 0.0)
        return search(from, listOf(to), avoid)
    }

    /** Ближайшая по времени пути из [targets] — один проход вместо маршрута до каждой. */
    fun findNearest(from: NodeId, targets: Collection<NodeId>, avoid: Set<EdgeKind> = emptySet()): NodeId? {
        if (graph.node(from) == null || targets.isEmpty()) return null
        if (from in targets) return from
        val end = search(from, targets, avoid)?.nodes?.lastOrNull() ?: return null
        return graph.node(end)?.entryOf ?: end
    }

    private fun search(from: NodeId, targets: Collection<NodeId>, avoid: Set<EdgeKind>): PathResult? {
        // У кабинета может быть несколько дверей: путь начинается у любой
        // двери кабинета отправления и кончается у ближайшей двери кабинета
        // назначения. Эвристика — до ближайшей из них, так она остаётся
        // нижней оценкой.
        val goals = targets.flatMap { graph.entrancesOf(it) }.mapNotNull { graph.node(it) }
        if (goals.isEmpty()) return null
        val goalIds = goals.mapTo(HashSet()) { it.id }
        fun estimate(n: Node) = goals.minOf { heuristic(n, it) }

        val gScore = HashMap<NodeId, Double>()
        val cameFrom = HashMap<NodeId, NodeId>()
        val edgeUsed = HashMap<NodeId, Edge>()
        val open = PriorityQueue<ScoredNode>(compareBy { it.fScore })
        for (id in graph.entrancesOf(from)) {
            val node = graph.node(id) ?: continue
            gScore[id] = 0.0
            open += ScoredNode(id, estimate(node))
        }
        val closed = HashSet<NodeId>()

        while (open.isNotEmpty()) {
            val current = open.poll()
            if (current.id in goalIds) {
                return reconstruct(cameFrom, edgeUsed, current.id, gScore.getValue(current.id))
            }
            if (!closed.add(current.id)) continue

            val currentG = gScore.getValue(current.id)
            for (edge in graph.edgesFrom(current.id)) {
                if (!edge.passableFrom(current.id) || edge.kind in avoid) continue
                val neighbor = edge.other(current.id)
                val nNode = graph.node(neighbor) ?: continue
                if (nNode.closed || !nNode.navigation) continue
                if (neighbor in closed) continue
                val tentative = currentG + edge.weight
                val known = gScore[neighbor]
                if (known == null || tentative < known) {
                    gScore[neighbor] = tentative
                    cameFrom[neighbor] = current.id
                    edgeUsed[neighbor] = edge
                    open += ScoredNode(neighbor, tentative + estimate(nNode))
                }
            }
        }
        return null
    }

    private fun reconstruct(
        cameFrom: Map<NodeId, NodeId>,
        edgeUsed: Map<NodeId, Edge>,
        end: NodeId,
        totalCost: Double,
    ): PathResult {
        val nodes = ArrayDeque<NodeId>()
        val edges = ArrayDeque<Edge>()
        var cur: NodeId? = end
        while (cur != null) {
            nodes.addFirst(cur)
            val prev = cameFrom[cur] ?: break
            edges.addFirst(edgeUsed.getValue(cur))
            cur = prev
        }
        return PathResult(nodes.toList(), edges.toList(), totalCost)
    }

    private fun heuristic(a: Node, b: Node): Double {
        // Прямая внутри корпуса может быть длиннее обхода через соседний корпус.
        if (hasBridges) return 0.0
        // Стоимость рёбер измеряется в секундах. Эвристика — нижняя
        // оценка времени по прямой, со скоростью внутри здания. Для
        // узлов разных корпусов или кампусного слоя возвращаем 0
        // (A* вырождается в Dijkstra на этих переходах, остаётся
        // корректным).
        if (a.building == null || b.building == null) return 0.0
        if (a.building != b.building) return 0.0
        val pxPerMeter = pxPerMeterByBuilding[a.building] ?: return 0.0
        val dx = a.x - b.x
        val dy = a.y - b.y
        val meters = sqrt(dx * dx + dy * dy) / pxPerMeter
        return meters / Weights.WALK_SPEED_INDOOR
    }

    private data class ScoredNode(val id: NodeId, val fScore: Double)
}

/**
 * Полный результат поиска: цепочка узлов от старта до финиша,
 * пройденные рёбра в том же порядке и суммарная стоимость пути.
 * Сторонний код по [edges] восстанавливает метрические длины и
 * собирает шаги для ответа API.
 */
data class PathResult(
    val nodes: List<NodeId>,
    val edges: List<Edge>,
    val totalCost: Double,
)
