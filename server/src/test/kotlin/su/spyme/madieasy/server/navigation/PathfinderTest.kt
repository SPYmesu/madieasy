package su.spyme.madieasy.server.navigation

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PathfinderTest {

    private val data = DataLoader.fromClasspath("navigation")
    private val pathfinder = Pathfinder(data.graph)

    @Test
    fun `путь между кабинетами одного этажа`() {
        val path = pathfinder.findPath("room-101-glk", "room-102-glk")
        assertNotNull(path)
        assertEquals("room-101-glk", path.nodes.first())
        assertEquals("room-102-glk", path.nodes.last())
        // Кабинеты соединены через якорные узлы коридора, чтобы линия
        // маршрута шла перпендикулярно стенам, а не наискосок.
        assertTrue(path.nodes.size >= 3)
        assertTrue(path.edges.all { it.kind == EdgeKind.CORRIDOR })
    }

    @Test
    fun `путь между этажами через лестницу или лифт`() {
        val path = pathfinder.findPath("room-101-glk", "room-201-glk")
        assertNotNull(path)
        // Должна быть ровно одна вертикальная связка (либо лестница,
        // либо рабочий лифт), не обе.
        val verticals = path.edges.filter { it.kind == EdgeKind.STAIRS || it.kind == EdgeKind.ELEVATOR }
        assertEquals(1, verticals.size)
    }

    @Test
    fun `маршрут на 1 этаж выбирает лестницу, а не лифт`() {
        val path = pathfinder.findPath("room-101-glk", "room-201-glk")
        assertNotNull(path)
        val verticalKind = path.edges.first { it.kind == EdgeKind.STAIRS || it.kind == EdgeKind.ELEVATOR }.kind
        assertEquals(EdgeKind.STAIRS, verticalKind, "на 1 этаж лестница должна быть дешевле лифта")
    }

    @Test
    fun `avoid убирает вид рёбер из маршрута`() {
        val byElevator = pathfinder.findPath("room-101-glk", "room-201-glk", avoid = setOf(EdgeKind.STAIRS))
        assertNotNull(byElevator)
        assertTrue(byElevator.edges.none { it.kind == EdgeKind.STAIRS })
        assertTrue(byElevator.edges.any { it.kind == EdgeKind.ELEVATOR })
    }

    @Test
    fun `нерабочий лифт не используется`() {
        val path = pathfinder.findPath("room-101-glk", "room-201-glk")
        assertNotNull(path)
        // Никакое ребро не должно ссылаться на elev-glk-b — он
        // отфильтрован в DataLoader.
        assertTrue(
            path.nodes.none { it.startsWith("elev-glk-b") },
            "путь не должен идти через нерабочий лифт: ${path.nodes}",
        )
    }

    @Test
    fun `нерабочий лифт отсутствует в графе целиком`() {
        assertNull(data.graph.node("elev-glk-b:1"))
        assertNull(data.graph.node("elev-glk-b:2"))
    }

    @Test
    fun `межкорпусной маршрут проходит через skybridge или двор`() {
        val path = pathfinder.findPath("room-101-glk", "room-101-nk")
        assertNotNull(path)
        // Маршрут должен пересечь границу корпусов одним из двух способов.
        val viaSkybridge = path.edges.any { it.kind == EdgeKind.SKYBRIDGE }
        val viaOutdoor = path.edges.any { it.kind == EdgeKind.OUTDOOR }
        assertTrue(viaSkybridge || viaOutdoor, "маршрут не пересёк двор и не прошёл по skybridge")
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
}
