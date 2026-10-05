package su.spyme.madieasy.server.navigation

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Точки на стыке слоёв маршрута: у каждого слоя своя система координат. */
class PolylineProjectionTest {

    private val service = NavigationService.fromClasspath("navigation")

    private val yard = Node("yard-1", NodeKind.YARD_JUNCTION, null, null, 218.8, 426.8)
    private val glkEntrance = Node("entrance-glk-a-1f", NodeKind.ENTRANCE, "glk", 1, 1010.3, 607.4, campusX = 192.3, campusY = 375.9)
    private val nkBridge = Node("bridge-nk-1-to-glk", NodeKind.BRIDGE, "nk", 1, 740.0, 320.0, campusX = 22.5, campusY = 234.0)
    private val glkStairs = Node("stairs-glk-a:1", NodeKind.STAIRS, "glk", 1, 500.0, 300.0)

    @Test
    fun `узел двора не попадает на план этажа`() {
        assertNull(service.projectOnto(yard, "glk:1"))
    }

    @Test
    fun `вход корпуса ложится на двор кампусными координатами`() {
        assertEquals(192.3 to 375.9, service.projectOnto(glkEntrance, "campus"))
    }

    @Test
    fun `узел соседнего корпуса не попадает на план этажа`() {
        assertNull(service.projectOnto(nkBridge, "glk:2"))
    }

    @Test
    fun `лестница переносится на соседний этаж своего корпуса`() {
        assertEquals(500.0 to 300.0, service.projectOnto(glkStairs, "glk:2"))
    }
}
