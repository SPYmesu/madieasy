package su.spyme.madieasy.server.navigation

import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class RouteStepsTest {
    @Test
    fun `a continuous indoor corridor is one instruction rather than one per graph edge`() {
        val service = NavigationService.fromClasspath("nav-fixture")
        val from = "room-101-glk"
        val to = "room-102-glk"
        val path = assertNotNull(Pathfinder(service.graph).findPath(from, to))
        assertTrue(path.edges.size > 1 && path.edges.all { it.kind == EdgeKind.CORRIDOR })
        val response = assertIs<RouteOutcome.Success>(service.route(from, to)).response
        assertEquals(listOf("start", "walk", "arrive"), response.steps.map { it.kind })
        val walk = response.steps[1]
        assertEquals(path.nodes.last(), walk.to)
        assertEquals("glk", walk.building)
        assertEquals(1, walk.floor)
        assertEquals(null, walk.outdoor)
        assertEquals((path.edges.sumOf { it.lengthMeters } * 10).roundToInt() / 10.0, walk.lengthM)
    }
}
