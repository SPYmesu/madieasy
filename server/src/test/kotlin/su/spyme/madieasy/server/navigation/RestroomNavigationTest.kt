package su.spyme.madieasy.server.navigation

import io.ktor.server.plugins.ratelimit.RateLimit
import su.spyme.madieasy.server.plugins.perIp
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.install
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RestroomNavigationTest {
    private fun room(id: String, type: String? = null, closed: Boolean = false) =
        Node(id, NodeKind.ROOM, "nk", 1, 0.0, 0.0,
            roomType = if (type == null) null else "restroom", restroomType = type, closed = closed)

    private fun graph(nodes: List<Node>, edges: List<Edge>): NavGraph = NavGraph(
        emptyList(), nodes.associateBy { it.id },
        nodes.associate { node -> node.id to edges.filter { it.a == node.id || it.b == node.id } }, emptyMap())

    private fun edge(a: String, b: String, cost: Double) =
        Edge(a, b, EdgeKind.CORRIDOR, cost, cost, false)

    private fun service(graph: NavGraph) = NavigationService.fromData(NavData(graph, emptyList()))

    @Test
    fun `closed room is unroutable and the route API reports room_closed`() = testApplication {
        val g = graph(listOf(room("start"), room("closed", "female", true)), listOf(edge("start", "closed", .2)))
        assertIs<RouteOutcome.RoomClosed>(service(g).route("start", "closed"))
        assertIs<RouteOutcome.RoomClosed>(service(g).route("closed", "nearest:wc-m"))
        assertNull(Pathfinder(g).findPath("start", "closed"))
        assertNull(Pathfinder(g).findPath("closed", "start"))
        application {
            install(ContentNegotiation) { json() }
            install(RateLimit) { perIp("nav-route") }
            routing { navigationRoutes(service(g)) }
        }
        assertTrue(client.get("/api/navigation/route?from=start&to=closed&client=web").bodyAsText().contains("room_closed"))
    }

    @Test
    fun `nearest toilet skips a closed one even when its door is open`() {
        val closed = room("closed", "female", true).copy(category = "wc-f")
        val door = Node("door-closed", NodeKind.JUNCTION, "nk", 1, 0.0, 0.0, entryOf = "closed")
        val open = room("open", "female").copy(category = "wc-f")
        val g = graph(listOf(room("start"), closed, door, open),
            listOf(edge("start", "door-closed", .1), edge("door-closed", "closed", .1), edge("start", "open", 1.0)))
        val route = assertIs<RouteOutcome.Success>(service(g).route("start", "nearest:wc-f"))
        assertEquals("open", route.response.to.id)
    }

    @Test
    fun `node with navigation false is neither a target nor a transit`() {
        val mid = room("mid").copy(navigation = false)
        val g = graph(listOf(room("a"), mid, room("b")), listOf(edge("a", "mid", .1), edge("mid", "b", .1)))
        assertNull(Pathfinder(g).findPath("a", "b"))
        assertNull(Pathfinder(g).findPath("a", "mid"))
    }
}
