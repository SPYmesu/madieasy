package su.spyme.madieasy.server.navigation

import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals

/** Данные навигации из одного графа корпуса `t` (двор и список корпусов пустые). */
internal fun loadSingleGraph(graphJson: String): NavData {
    val dir = Files.createTempDirectory("nav-single").toFile()
    try {
        File(dir, "buildings.json").writeText(
            """{"buildings":[{"id":"t","name":"Т","shortName":"Т","floors":[],"entrances":[]}]}""",
        )
        File(dir, "campus.json").writeText("""{"nodes":[],"edges":[]}""")
        File(dir, "graphs").mkdir()
        File(dir, "graphs/t.json").writeText(graphJson)
        return DataLoader.fromDirectory(dir)
    } finally {
        dir.deleteRecursively()
    }
}

class DanglingEdgesTest {

    private fun load(graphJson: String) = loadSingleGraph(graphJson)

    @Test
    fun `ребро к несуществующему узлу попадает в danglingEdges`() {
        val data = load(
            """{"buildingId":"t","nodes":[
                {"id":"a","kind":"junction","floor":1},{"id":"b","kind":"junction","floor":1}],
              "edges":[
                {"a":"a","b":"b","kind":"corridor","lengthM":5},
                {"a":"b","b":"ghost","kind":"corridor","lengthM":5}]}""",
        )
        assertEquals(listOf("b ↔ ghost"), data.danglingEdges)
    }

    @Test
    fun `ребро к нерабочему лифту не считается висячим`() {
        val data = load(
            """{"buildingId":"t","nodes":[
                {"id":"a","kind":"junction","floor":1},
                {"id":"lift","kind":"elevator","floors":[1,2],"working":false}],
              "edges":[{"a":"a","b":"lift:1","kind":"corridor","lengthM":5}]}""",
        )
        assertEquals(emptyList(), data.danglingEdges)
    }
}
