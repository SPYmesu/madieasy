package su.spyme.madieasy.server.navigation

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class DataLoaderPositionsTest {
    private fun load(positions: String): NavGraph {
        val files = mapOf(
            "buildings.json" to """{"buildings":[{"id":"glk","name":"ГК","shortName":"ГК","pxPerMeter":10,"floors":[{"num":1,"name":"1"},{"num":2,"name":"2"}],"entrances":[]}]}""",
            "campus.json" to """{"nodes":[],"edges":[]}""",
            "graphs/glk.json" to """{"buildingId":"glk","nodes":[{"id":"stairs-glk-a","kind":"stairs","floors":[1,2],"x":10,"y":20$positions},{"id":"elev-glk-a","kind":"elevator","floors":[1,2],"x":30,"y":40,"upTo":2,"waitSec":35}],"edges":[]}""",
        )
        return DataLoader.fromSource { files[it] }.graph
    }

    @Test
    fun `shaft instances use their own floor coordinates and preserve vertical edges`() {
        val graph = load(""", "positions":{"1":{"x":100,"y":200},"2":{"x":120,"y":240}}""")
        val first = assertNotNull(graph.node("stairs-glk-a:1"))
        val second = assertNotNull(graph.node("stairs-glk-a:2"))
        assertEquals(100.0, first.x)
        assertEquals(200.0, first.y)
        assertEquals(120.0, second.x)
        assertEquals(240.0, second.y)
        assertTrue(graph.edgesFrom(first.id).any { it.b == second.id && it.kind == EdgeKind.STAIRS })
        val lift = graph.edgesFrom("elev-glk-a:1").single()
        assertEquals("elev-glk-a:2", lift.b)
        assertTrue(lift.oneWay)
    }

    @Test
    fun `omitted floor positions fall back to legacy shared coordinates`() {
        val graph = load(""", "positions":{"2":{"x":120,"y":240}}""")
        assertEquals(10.0, assertNotNull(graph.node("stairs-glk-a:1")).x)
        assertEquals(120.0, assertNotNull(graph.node("stairs-glk-a:2")).x)
        val legacy = load("")
        assertEquals(20.0, assertNotNull(legacy.node("stairs-glk-a:1")).y)
        assertEquals(20.0, assertNotNull(legacy.node("stairs-glk-a:2")).y)
    }

    @Test
    fun `position for an unserved floor is rejected`() {
        val error = assertFailsWith<IllegalArgumentException> {
            load(""", "positions":{"3":{"x":120,"y":240}}""")
        }
        assertTrue(error.message.orEmpty().contains("floors"))
    }
}
