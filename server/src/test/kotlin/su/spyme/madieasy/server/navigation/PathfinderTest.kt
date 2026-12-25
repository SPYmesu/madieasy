package su.spyme.madieasy.server.navigation

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PathfinderTest {

    private val data = DataLoader.fromClasspath("nav-fixture")
    private val pathfinder = Pathfinder(data.graph)

    @Test
    fun `путь между кабинетами одного этажа`() {
        val path = pathfinder.findPath("room-101-glk", "room-102-glk")
        assertNotNull(path)
        // Кабинеты соединены через якорные узлы коридора, чтобы линия
        // маршрута шла перпендикулярно стенам, а не наискосок: 4 + 16 + 4 м.
        assertEquals(
            listOf("room-101-glk", "door-101-103-glk", "door-102-104-glk", "room-102-glk"),
            path.nodes,
        )
        assertTrue(path.edges.all { it.kind == EdgeKind.CORRIDOR })
        assertEquals(24.0, path.edges.sumOf { it.lengthMeters })
        assertEquals(24.0 / 1.3, path.totalCost, 1e-9)
    }

    @Test
    fun `маршрут на 1 этаж идёт по лестнице, а не по лифту`() {
        val path = pathfinder.findPath("room-101-glk", "room-201-glk")
        assertNotNull(path)
        // Ровно одна вертикальная связка, и это лестница: на 1 этаж она дешевле лифта.
        val verticals = path.edges.filter { it.kind == EdgeKind.STAIRS || it.kind == EdgeKind.ELEVATOR }
        assertEquals(1, verticals.size)
        assertEquals(EdgeKind.STAIRS, verticals.single().kind)
    }

    @Test
    fun `avoid убирает вид рёбер из маршрута`() {
        val byElevator = pathfinder.findPath("room-101-glk", "room-201-glk", avoid = setOf(EdgeKind.STAIRS))
        assertNotNull(byElevator)
        assertTrue(byElevator.edges.none { it.kind == EdgeKind.STAIRS })
        assertTrue(byElevator.edges.any { it.kind == EdgeKind.ELEVATOR })
    }

    @Test
    fun `нерабочий лифт не используется, хотя был бы на кратчайшем пути`() {
        // Рабочий лифт elev-glk-b вёл бы напрямую: 4 + 4 м пешком и 30 + 5 с кабины,
        // 8 / 1.3 + 35 = 41.2 с. Без него — по лестнице: 42 м пешком и 15 с,
        // 42 / 1.3 + 15 = 47.3 с.
        val path = pathfinder.findPath("corr-glk-1f-anchor-690", "corr-glk-2f-anchor-690")
        assertNotNull(path)
        assertEquals(
            listOf(
                "corr-glk-1f-anchor-690", "corr-glk-1f-anchor-610", "corr-glk-1f-anchor-520", "stairs-glk-a:1",
                "stairs-glk-a:2", "corr-glk-2f-anchor-520", "corr-glk-2f-junction-b", "corr-glk-2f-anchor-690",
            ),
            path.nodes,
        )
        assertEquals(42.0 / 1.3 + 15.0, path.totalCost, 1e-9)
    }

    @Test
    fun `нерабочий лифт отсутствует в графе целиком`() {
        assertNull(data.graph.node("elev-glk-b:1"))
        assertNull(data.graph.node("elev-glk-b:2"))
    }

    @Test
    fun `межкорпусной маршрут идёт по skybridge, а не через двор`() {
        val path = pathfinder.findPath("room-101-glk", "room-101-nk")
        assertNotNull(path)
        // Через переход: ГК 1 этаж до лестницы 46 м, лестница (15 с), ГК 2 этаж до перехода
        // 4 + 9 + 13 = 26 м, переход 20 м, НК 14 + 8 + 12 + 10 + 16 + 4 = 64 м:
        // (46 + 26 + 20 + 64) / 1.3 + 15 = 135 с.
        // Через двор только улица 299 м / 1.2 ≈ 249 с — заведомо дольше.
        assertEquals(135.0, path.totalCost, 1e-9)
        assertEquals(1, path.edges.count { it.kind == EdgeKind.SKYBRIDGE })
        assertTrue(path.edges.none { it.kind == EdgeKind.OUTDOOR }, "двор не нужен: ${path.nodes}")
    }

    @Test
    fun `ребро oneWay из графа проходится только от a к b`() {
        // Короткий проход a → b только на вход, обратно – в обход через c.
        val graph = loadSingleGraph(
            """{"buildingId":"t","nodes":[
                {"id":"a","kind":"junction","floor":1},{"id":"b","kind":"junction","floor":1},
                {"id":"c","kind":"junction","floor":1}],
              "edges":[
                {"a":"a","b":"b","kind":"corridor","lengthM":1,"oneWay":true},
                {"a":"a","b":"c","kind":"corridor","lengthM":5},
                {"a":"c","b":"b","kind":"corridor","lengthM":5}]}""",
        ).graph
        assertEquals(listOf("a", "b"), Pathfinder(graph).findPath("a", "b")?.nodes)
        assertEquals(listOf("b", "c", "a"), Pathfinder(graph).findPath("b", "a")?.nodes)
    }

    @Test
    fun `лифт с upTo возит только вверх`() {
        // elev-glk-a в фикстуре — upTo 2: вверх лифтом, вниз только лестницей.
        val up = pathfinder.findPath("elev-glk-a:1", "elev-glk-a:2")
        assertNotNull(up)
        assertTrue(up.edges.any { it.kind == EdgeKind.ELEVATOR })
        val down = pathfinder.findPath("elev-glk-a:2", "elev-glk-a:1")
        assertNotNull(down)
        assertTrue(down.edges.none { it.kind == EdgeKind.ELEVATOR }, "вниз лифтом: ${down.nodes}")
    }

    @Test
    fun `к кабинету с двумя дверями - через ближайшую`() {
        // От входа ближе вторая дверь 102, от 101 — основная.
        assertEquals("entry-102-b-glk", pathfinder.findPath("main-entrance-glk", "room-102-glk")?.nodes?.last())
        assertEquals("room-102-glk", pathfinder.findPath("room-101-glk", "room-102-glk")?.nodes?.last())
        // И в обратную сторону путь начинается у ближайшей двери.
        assertEquals("entry-102-b-glk", pathfinder.findPath("room-102-glk", "main-entrance-glk")?.nodes?.first())
    }

    @Test
    fun `маршрут к самому себе - один узел, нулевая стоимость`() {
        val path = pathfinder.findPath("room-101-glk", "room-101-glk")
        assertNotNull(path)
        assertEquals(listOf("room-101-glk"), path.nodes)
        assertEquals(0.0, path.totalCost)
        assertTrue(path.edges.isEmpty())
    }

    @Test
    fun `неизвестный узел дает null`() {
        assertNull(pathfinder.findPath("room-999-glk", "room-101-glk"))
        assertNull(pathfinder.findPath("room-101-glk", "room-999-glk"))
    }

    @Test
    fun `a shorter path can leave and return to the same building`() {
        val nodes = listOf(
            Node("start", NodeKind.ROOM, "glk", 1, 0.0, 0.0),
            Node("goal", NodeKind.ROOM, "glk", 1, 1000.0, 0.0),
            Node("glk-passage", NodeKind.BRIDGE, "glk", 1, -100.0, 0.0),
            Node("nk-passage-a", NodeKind.BRIDGE, "nk", 1, 0.0, 0.0),
            Node("nk-passage-b", NodeKind.BRIDGE, "nk", 1, 10.0, 0.0),
        )
        val edges = listOf(
            Edge("start", "goal", EdgeKind.CORRIDOR, 100.0, 100.0 / Weights.WALK_SPEED_INDOOR),
            Edge("start", "glk-passage", EdgeKind.CORRIDOR, 10.0, 10.0 / Weights.WALK_SPEED_INDOOR),
            Edge("glk-passage", "nk-passage-a", EdgeKind.SKYBRIDGE, 1.0, 1.0 / Weights.WALK_SPEED_INDOOR),
            Edge("nk-passage-a", "nk-passage-b", EdgeKind.CORRIDOR, 1.0, 1.0 / Weights.WALK_SPEED_INDOOR),
            Edge("nk-passage-b", "goal", EdgeKind.SKYBRIDGE, 1.0, 1.0 / Weights.WALK_SPEED_INDOOR),
        )
        val graph = NavGraph(data.graph.buildings, nodes.associateBy { it.id },
            nodes.associate { node -> node.id to edges.filter { it.a == node.id || it.b == node.id } }, emptyMap())
        val result = assertNotNull(Pathfinder(graph).findPath("start", "goal"))
        assertEquals(listOf("start", "glk-passage", "nk-passage-a", "nk-passage-b", "goal"), result.nodes)
        assertEquals(13.0 / Weights.WALK_SPEED_INDOOR, result.totalCost, 1e-6)
    }

    @Test
    fun `через закрытый дополнительный вход маршрут не начинается`() {
        fun path(entrance: Node): PathResult? {
            val nodes = listOf(
                Node("start", NodeKind.ROOM, "t", 1, 0.0, 0.0),
                entrance,
                Node("goal", NodeKind.ROOM, "t", 1, 5.0, 0.0),
            )
            val edge = Edge("side", "goal", EdgeKind.CORRIDOR, 5.0, 5.0)
            return Pathfinder(NavGraph(emptyList(), nodes.associateBy { it.id }, mapOf("side" to listOf(edge), "goal" to listOf(edge)), emptyMap()))
                .findPath("start", "goal")
        }
        val open = Node("side", NodeKind.JUNCTION, "t", 1, 0.0, 0.0, entryOf = "start")
        assertEquals(listOf("side", "goal"), path(open)?.nodes)
        assertNull(path(open.copy(closed = true)))
        assertNull(path(open.copy(navigation = false)))
    }

    /**
     * Ромб A–D с двумя ветками. Ветка через C лежит на прямой A–D,
     * но она дороже: 6.5 + 12 = 18.5 с. Ветка через B
     * в стороне, зато 7 + 7 = 14 с. Поиск обязан доработать до 14, а не остановиться
     * на первой найденной цели.
     */
    @Test
    fun `из двух веток ромба берётся кратчайшая`() {
        fun junction(id: String, x: Double, y: Double) = Node(id, NodeKind.JUNCTION, "t", 1, x, y)
        fun corridor(a: String, b: String, weight: Double) = Edge(a, b, EdgeKind.CORRIDOR, weight, weight)

        val nodes = listOf(
            junction("A", 0.0, 0.0),
            junction("B", 6.5, 5.0),
            junction("C", 6.5, 0.0),
            junction("D", 13.0, 0.0),
        )
        val edges = listOf(
            corridor("A", "C", 6.5),
            corridor("C", "D", 12.0),
            corridor("A", "B", 7.0),
            corridor("B", "D", 7.0),
        )
        val adjacency = HashMap<NodeId, MutableList<Edge>>()
        for (e in edges) {
            adjacency.getOrPut(e.a) { mutableListOf() } += e
            adjacency.getOrPut(e.b) { mutableListOf() } += e
        }
        val graph = NavGraph(
            buildings = listOf(BuildingMeta("t", "Тест", "Т", 1.0, emptyList(), emptyList())),
            nodesById = nodes.associateBy { it.id },
            edgesByNode = adjacency,
            roomsBySearchKey = emptyMap(),
        )

        val path = Pathfinder(graph).findPath("A", "D")

        assertNotNull(path)
        assertEquals(listOf("A", "B", "D"), path.nodes)
        assertEquals(14.0, path.totalCost, 1e-9)
    }
}
