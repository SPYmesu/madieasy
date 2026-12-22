package su.spyme.madieasy.server.navigation

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Полезные точки («ближайший туалет») и карточка кабинета с кафедрой. */
class NavigationPoiTest {

    private val service = NavigationService.fromClasspath("nav-fixture")

    private fun nearestFrom(from: String, category: String): String {
        val out = service.route(from, NEAREST_PREFIX + category)
        assertIs<RouteOutcome.Success>(out)
        return out.response.to.id
    }

    @Test
    fun `ближайшая точка категории считается по пути, а не по этажу`() {
        // С 1 этажа до туалета на своём этаже 61 м, до того, что над кабинетом, — 90 м и лестница.
        assertEquals("poi-wc-m-1-glk-1f", nearestFrom("room-101-glk", "wc-m"))
        assertEquals("poi-wc-m-2-glk-2f", nearestFrom("room-201-glk", "wc-m"))
        assertEquals("poi-wc-f-1-glk-1f", nearestFrom("room-101-glk", "wc-f"))
    }

    @Test
    fun `туалет-помещение без точки poi сам находится как ближайший`() {
        // 202 в фикстуре – женский туалет (roomType/restroomType), отдельной точки poi-wc-f у него нет.
        assertEquals("room-202-glk", nearestFrom("room-201-glk", "wc-f"))
    }

    @Test
    fun `категория без точек и неизвестная категория`() {
        assertEquals(RouteOutcome.NoPath, service.route("room-101-glk", "${NEAREST_PREFIX}atm"))
        assertIs<RouteOutcome.InvalidRoom>(service.route("room-101-glk", "${NEAREST_PREFIX}spa"))
    }

    @Test
    fun `поиск по слову предлагает ближайшую точку первой`() {
        val ids = { q: String -> service.search(q).map { it.id } }
        assertEquals(listOf("${NEAREST_PREFIX}wc-m", "${NEAREST_PREFIX}wc-f"), ids("туалет").take(2))
        assertEquals("${NEAREST_PREFIX}wc-m", ids("туалет м").first())
        assertTrue("${NEAREST_PREFIX}wc-f" !in ids("мужской туалет"))
        // Банкоматов на схемах нет — и предлагать нечего.
        assertTrue(ids("банкомат").none { it.startsWith(NEAREST_PREFIX) })
        assertTrue(ids("101").none { it.startsWith(NEAREST_PREFIX) })
    }

    @Test
    fun `туалет ищется только в корпусе отправления`() {
        // Туалеты в фикстуре только в ГК: из НК ни маршрута, ни подсказки «ближайший».
        assertEquals(RouteOutcome.NoPath, service.route("room-101-nk", "${NEAREST_PREFIX}wc-m"))
        assertTrue(service.search("туалет", from = "room-101-nk").none { it.id.startsWith(NEAREST_PREFIX) })
        assertEquals("${NEAREST_PREFIX}wc-m", service.search("туалет", from = "room-101-glk").first().id)
    }

    @Test
    fun `поиск находит кабинеты кафедры по названию и сокращению`() {
        val ids = { q: String -> service.search(q).map { it.id } }
        assertEquals(setOf("room-103-glk", "room-201-glk"), ids("йотовые").toSet())
        assertEquals(setOf("room-103-glk", "room-201-glk"), ids("кафедра ЗЙС").toSet())
        assertTrue("room-103-glk" !in ids("кафедра апп"))
        // Середина слова («товые» в «зеттовые») – не совпадение, как «тир» в «проектирование».
        assertTrue("room-103-glk" !in ids("товые"))
    }

    @Test
    fun `карточка кабинета несёт кафедру из rooms-info`() {
        val info = service.roomInfo("102")
        assertEquals("room-102-glk", info?.room?.id)
        assertEquals(listOf("Кафедра «__SMOKE__»"), info?.departments?.map { it.title })
        assertEquals(emptyList(), service.roomInfo("room-101-glk")?.departments)
        assertEquals("Туалет (М)", service.roomInfo("poi-wc-m-1-glk-1f")?.room?.displayName)
        assertNull(service.roomInfo("999"))
    }

    @Test
    fun `поиск отдаёт тип и подразделение из room-types`() {
        val room = service.search("102").first { it.id == "room-102-glk" }
        assertEquals("lab", room.kind)
        assertEquals("Кафедра «Тест»", room.unit)
        assertNull(service.search("101").first { it.id == "room-101-glk" }.kind)
    }

    @Test
    fun `полные ФИО сотрудников — только однозначные`() {
        assertEquals(
            mapOf(
                "z9_test_nonexistent|ии" to "Z9_TEST_NONEXISTENT Иван Иванович",
                // Один человек в двух написаниях — одно имя; «ё» в ключе — как «е».
                "тестов|пи" to "Тестов Пётр Иванович",
                "елкина|ап" to "Ёлкина Алёна Петровна",
            ),
            service.teacherFullNames,
        )
    }

    @Test
    fun `граф двора для инспектора – точки двора и входы в координатах двора`() {
        val g = service.floorGraph(CAMPUS_LAYER, 0)!!
        val ids = g.nodes.map { it.id }.toSet()
        assertTrue("yard-1" in ids && "main-entrance-glk" in ids)
        assertTrue(g.edges.any { setOf(it.a, it.b) == setOf("main-entrance-glk", "yard-1") })
    }
}
