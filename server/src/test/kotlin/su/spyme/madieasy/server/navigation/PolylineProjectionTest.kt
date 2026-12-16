package su.spyme.madieasy.server.navigation

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Точки на стыке слоёв маршрута: у каждого слоя своя система координат. */
class PolylineProjectionTest {

    @Test
    fun `two connected visits to the same floor remain separate in both directions`() {
        val nodes = listOf(
            Node("room-101-glk", NodeKind.ROOM, "glk", 1, 0.0, 10.0),
            Node("exit-a", NodeKind.ENTRANCE, "glk", 1, 10.0, 10.0, campusX = 0.0, campusY = 0.0),
            Node("yard", NodeKind.YARD_JUNCTION, null, null, 5.0, 0.0),
            Node("exit-b", NodeKind.ENTRANCE, "glk", 1, 30.0, 10.0, campusX = 10.0, campusY = 0.0),
            Node("room-102-glk", NodeKind.ROOM, "glk", 1, 40.0, 10.0),
        )
        val edges = nodes.zipWithNext().map { (a, b) ->
            Edge(a.id, b.id, if (a.kind == NodeKind.YARD_JUNCTION || b.kind == NodeKind.YARD_JUNCTION)
                EdgeKind.OUTDOOR else EdgeKind.CORRIDOR, 1.0, 2.0)
        }
        val graph = NavGraph(emptyList(), nodes.associateBy { it.id },
            nodes.associate { n -> n.id to edges.filter { it.a == n.id || it.b == n.id } }, emptyMap())
        val service = NavigationService.fromData(NavData(graph, emptyList()))
        val expected = listOf(listOf(listOf(0.0, 10.0), listOf(10.0, 10.0)),
            listOf(listOf(30.0, 10.0), listOf(40.0, 10.0)))
        for (reverse in listOf(false, true)) {
            val route = (service.route(if (reverse) "room-102-glk" else "room-101-glk",
                if (reverse) "room-101-glk" else "room-102-glk") as RouteOutcome.Success).response
            val parts = route.polylineSegmentsByFloor.getValue("glk:1")
            assertEquals(if (reverse) expected.reversed().map { it.reversed() } else expected, parts)
            assertEquals(parts.first(), route.polylineByFloor["glk:1"])
            assertTrue(route.polylineByFloor.getValue("campus").size >= 2)
        }
    }

    private val service = NavigationService.fromClasspath("nav-fixture")

    private val yard = Node("yard-1", NodeKind.YARD_JUNCTION, null, null, 290.0, 392.0)
    private val glkEntrance = Node("entrance-glk-a-1f", NodeKind.ENTRANCE, "glk", 1, 1000.0, 600.0, campusX = 120.0, campusY = 300.0)
    private val nkBridge = Node("bridge-nk-1-to-glk", NodeKind.BRIDGE, "nk", 1, 740.0, 320.0, campusX = 50.0, campusY = 230.0)
    private val glkStairs = Node("stairs-glk-a:1", NodeKind.STAIRS, "glk", 1, 500.0, 300.0)

    @Test
    fun `узел двора не попадает на план этажа`() {
        assertNull(service.projectOnto(yard, "glk:1"))
    }

    @Test
    fun `вход корпуса ложится на двор кампусными координатами`() {
        assertEquals(120.0 to 300.0, service.projectOnto(glkEntrance, "campus"))
    }

    @Test
    fun `узел соседнего корпуса не попадает на план этажа`() {
        assertNull(service.projectOnto(nkBridge, "glk:2"))
    }

    @Test
    fun `лестница не переносит координаты площадки на соседний этаж`() {
        assertNull(service.projectOnto(glkStairs, "glk:2"))
        assertEquals(500.0 to 300.0, service.projectOnto(glkStairs, "glk:1"))
    }
}
