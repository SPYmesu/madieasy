package su.spyme.madieasy.server.navigation

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class AliasResolverTest {

    @Test
    fun `явный алиас номера имеет приоритет над существующим номерным узлом`() {
        val room = Node("room-725k-nk", NodeKind.ROOM, "nk", 7, 0.0, 0.0)
        val old = room.copy(id = "room-725-nk")
        val graph = NavGraph(emptyList(), listOf(room, old).associateBy { it.id }, emptyMap(),
            listOf("725к", "725н", "725кн").associateWith { room })
        val resolver = AliasResolver(graph)
        for (name in listOf("725К", "725Н", "725кн")) {
            val outcome = assertIs<AliasResolver.Outcome.Found>(resolver.resolve(name))
            assertEquals(room.id, outcome.node.id)
        }
    }

    @Test
    fun `буква корпуса через пробел не срезается до номера ГК`() {
        val nk = Node("room-510-nk", NodeKind.ROOM, "nk", 5, 0.0, 0.0)
        val archive = Node("room-507-glk", NodeKind.ROOM, "glk", 5, 0.0, 0.0)
        val graph = NavGraph(emptyList(), listOf(nk, archive).associateBy { it.id }, emptyMap(),
            mapOf("510" to archive))
        for (name in listOf("510 н", "510 Н", "510  н")) {
            val outcome = assertIs<AliasResolver.Outcome.Found>(AliasResolver(graph).resolve(name))
            assertEquals(nk.id, outcome.node.id, name)
        }
    }

    private val data = DataLoader.fromClasspath("nav-fixture")
    private val resolver = AliasResolver(data.graph)

    @Test
    fun `pattern резолвит кабинет ГК без суффикса`() {
        val out = resolver.resolve("101")
        assertIs<AliasResolver.Outcome.Found>(out)
        assertEquals("room-101-glk", out.node.id)
    }

    @Test
    fun `pattern case-insensitive принимает кириллический суффикс`() {
        val out = resolver.resolve("101Н")
        assertIs<AliasResolver.Outcome.Found>(out)
        assertEquals("room-101-nk", out.node.id)
    }

    @Test
    fun `подкабинет с латинской буквой в id`() {
        // В графе нет, но ожидаемый id должен быть с латинской 'a'.
        val out = resolver.resolve("302а")
        assertIs<AliasResolver.Outcome.PatternMatchedButMissing>(out)
        assertEquals("room-302a-glk", out.expectedId)
    }

    @Test
    fun `буква подкабинета и буква корпуса вместе`() {
        val nk = resolver.resolve("501ан")
        assertIs<AliasResolver.Outcome.PatternMatchedButMissing>(nk)
        assertEquals("room-501a-nk", nk.expectedId)
        val glk = resolver.resolve("141к")
        assertIs<AliasResolver.Outcome.PatternMatchedButMissing>(glk)
        assertEquals("room-141k-glk", glk.expectedId)
    }

    @Test
    fun `подкабинет после буквы корпуса — тот же кабинет`() {
        val after = resolver.resolve("315нв")
        assertIs<AliasResolver.Outcome.PatternMatchedButMissing>(after)
        assertEquals("room-315v-nk", after.expectedId)
        assertEquals(after, resolver.resolve("315вн"))
        // Две буквы подкабинета — уже не номер кабинета.
        assertIs<AliasResolver.Outcome.Unresolved>(resolver.resolve("315анв"))
    }

    @Test
    fun `pattern - валидный, но узла нет - PatternMatchedButMissing`() {
        val out = resolver.resolve("403л")
        assertIs<AliasResolver.Outcome.PatternMatchedButMissing>(out)
        assertEquals("room-403-lab", out.expectedId)
    }

    @Test
    fun `pattern отвергает невалидные этажи`() {
        // 9 этаж в ГК не существует (там только 1-5).
        val out = resolver.resolve("999")
        assertEquals(AliasResolver.Outcome.Unresolved, out)
    }

    @Test
    fun `lookup находит именной кабинет по canonicalName`() {
        val out = resolver.resolve("Актовый зал")
        assertIs<AliasResolver.Outcome.Found>(out)
        assertEquals("actovy-zal-glk", out.node.id)
    }

    @Test
    fun `lookup не зависит от регистра и лишних пробелов`() {
        val variants = listOf("АКТЗАЛ", "акт.   зал", "  Актовый   ЗАЛ ")
        for (v in variants) {
            val out = resolver.resolve(v)
            assertIs<AliasResolver.Outcome.Found>(out, "не сматчилось: $v")
            assertEquals("actovy-zal-glk", out.node.id, "для $v")
        }
    }

    @Test
    fun `фолбэк отбрасывает скобку и резолвит остаток`() {
        val out = resolver.resolve("101 (РТФ)")
        assertIs<AliasResolver.Outcome.Found>(out)
        assertEquals("room-101-glk", out.node.id)
    }

    @Test
    fun `неизвестная строка возвращает Unresolved`() {
        val out = resolver.resolve("просто текст без кабинета")
        assertEquals(AliasResolver.Outcome.Unresolved, out)
    }

    @Test
    fun `пустая строка возвращает Unresolved`() {
        assertEquals(AliasResolver.Outcome.Unresolved, resolver.resolve(""))
        assertEquals(AliasResolver.Outcome.Unresolved, resolver.resolve("   "))
    }
}
