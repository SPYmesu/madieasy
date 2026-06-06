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
 * лежат в разных корпусах или в кампусном слое, эвристика обнуляется
 * — A* в этом случае вырождается в Dijkstra (всё ещё корректно).
 */
class Pathfinder(private val graph: NavGraph) {

    private val pxPerMeterByBuilding: Map<String, Double> =
        graph.buildings.associate { it.id to it.pxPerMeter }

    fun findPath(from: NodeId, to: NodeId): PathResult? {
        val start = graph.node(from) ?: return null
        val goal = graph.node(to) ?: return null
        if (from == to) return PathResult(listOf(from), emptyList(), 0.0)

        val gScore = HashMap<NodeId, Double>().apply { put(from, 0.0) }
        val cameFrom = HashMap<NodeId, NodeId>()
        val edgeUsed = HashMap<NodeId, Edge>()
        val open = PriorityQueue<ScoredNode>(compareBy { it.fScore })
        open += ScoredNode(from, heuristic(start, goal))
        val closed = HashSet<NodeId>()

        while (open.isNotEmpty()) {
            val current = open.poll()
            if (current.id == to) {
                return reconstruct(cameFrom, edgeUsed, to, gScore.getValue(to))
            }
            if (!closed.add(current.id)) continue

            val currentG = gScore.getValue(current.id)
            for (edge in graph.edgesFrom(current.id)) {
                val neighbor = edge.other(current.id)
                if (neighbor in closed) continue
                val tentative = currentG + edge.weight
                val known = gScore[neighbor]
                if (known == null || tentative < known) {
                    gScore[neighbor] = tentative
                    cameFrom[neighbor] = current.id
                    edgeUsed[neighbor] = edge
                    val nNode = graph.node(neighbor) ?: continue
                    open += ScoredNode(neighbor, tentative + heuristic(nNode, goal))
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
