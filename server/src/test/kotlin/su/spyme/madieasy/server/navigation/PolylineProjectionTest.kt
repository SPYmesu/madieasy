package su.spyme.madieasy.server.navigation

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Точки на стыке слоёв маршрута: у каждого слоя своя система координат. */
class PolylineProjectionTest {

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
    fun `площадка лестницы не переносится на соседний этаж`() {
        // У каждого этажа своя площадка (positions): чужая на плане дала бы петлю у клетки.
        assertNull(service.projectOnto(glkStairs, "glk:2"))
        assertEquals(500.0 to 300.0, service.projectOnto(glkStairs, "glk:1"))
    }
}
