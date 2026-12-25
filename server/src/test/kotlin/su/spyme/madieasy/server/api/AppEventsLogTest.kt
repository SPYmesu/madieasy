package su.spyme.madieasy.server.api

import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.http.encodeURLParameter
import io.ktor.server.application.install
import io.ktor.server.plugins.ratelimit.RateLimit
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import su.spyme.madieasy.data.model.Group
import su.spyme.madieasy.server.cache.CacheService
import su.spyme.madieasy.server.captureLog
import su.spyme.madieasy.server.navigation.NavigationService
import su.spyme.madieasy.server.navigation.navigationRoutes
import su.spyme.madieasy.server.offlineMadi
import su.spyme.madieasy.server.plugins.configureSerialization
import su.spyme.madieasy.server.plugins.perIp
import su.spyme.madieasy.server.seed
import su.spyme.madieasy.server.service.MadiService
import su.spyme.madieasy.server.standardLogKeys
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * Строки лога `AppEvents` в том виде, в каком их пишет боевой энкодер
 * logback: поля события лежат на верхнем уровне JSON — по ним Loki
 * разбирает `| json`, и по ним же строятся панели аналитики.
 */
class AppEventsLogTest {

    private val standardKeys = standardLogKeys()

    private fun JsonObject.str(key: String): String? = this[key]?.jsonPrimitive?.content

    /** Отправляет [events] в `/api/_events` и возвращает записанные строки лога. */
    private fun log(
        events: String,
        service: MadiService = offlineMadi(),
        zaochGroups: Set<String> = emptySet(),
    ): List<JsonObject> = captureLog("AppEvents") {
        testApplication {
            application {
                configureSerialization()
                install(RateLimit) { perIp("app-events") }
                routing { eventsRoutes(SimpleMeterRegistry(), service) { zaochGroups } }
            }
            client.post("/api/_events") {
                contentType(ContentType.Application.Json)
                setBody("[$events]")
            }
        }
    }

    @Test
    fun `поля вне белого списка extra в лог не попадают`() {
        val line = log(
            """{"kind":"event","app":"webapp","anonymousId":"smoke-test","name":"__SMOKE__",""" +
                """"extra":{"lang":"ru","notAllowed":"x"}}"""
        ).single()

        assertEquals(standardKeys + setOf("kind", "app", "anonymousId", "name", "lang"), line.keys)
        assertEquals("ru", line.str("lang"))
        assertEquals("__SMOKE__", line.str("msg"))
        assertEquals("AppEvents", line.str("logger"))
    }

    @Test
    fun `из запроса навигатора вырезаются телефон, почта и ссылка`() {
        val line = log(
            """{"kind":"event","app":"webapp","anonymousId":"smoke-test","name":"__SMOKE__",""" +
                """"extra":{"navQuery":"тир +7 (916) 123-45-67 ivan@mail.ru vk.com/ivanov","navTo":"room-101-glk"}}"""
        ).single()

        assertEquals("тир [номер] [почта] [ссылка]", line.str("navQuery"))
        assertEquals("room-101-glk", line.str("navTo"))
    }

    @Test
    fun `почта на границе длины и вставленный текст в запрос навигатора не попадают`() {
        fun query(text: String) = log(
            """{"kind":"event","app":"webapp","anonymousId":"smoke-test","name":"__SMOKE__","extra":{"navQuery":"$text"}}"""
        ).single().str("navQuery")

        assertEquals("кабинет [почта]", query("кабинет" + " ".repeat(50) + "ivanov@mail.ru"))
        assertEquals("", query("а".repeat(301)))
    }

    @Test
    fun `плейсхолдер названия группы заменяется настоящим именем`() {
        val cache = CacheService(SimpleMeterRegistry())
        cache.seed("groups", listOf(Group(9959, "Z9_TEST_NONEXISTENT")))

        val line = log(
            """{"kind":"event","app":"webapp","anonymousId":"smoke-test","name":"__SMOKE__",""" +
                """"extra":{"groupId":9959,"groupName":"#9959"}}""",
            offlineMadi(cache),
        ).single()

        assertEquals("9959", line.str("groupId"))
        assertEquals("Z9_TEST_NONEXISTENT", line.str("groupName"))
    }

    @Test
    fun `выдуманное имя при настоящем id заменяется именем из справочника`() {
        val cache = CacheService(SimpleMeterRegistry())
        cache.seed("groups", listOf(Group(9959, "Z9_TEST_NONEXISTENT")))

        val line = log(
            """{"kind":"event","app":"webapp","anonymousId":"smoke-test","name":"__SMOKE__",""" +
                """"extra":{"groupId":9959,"groupName":"__SMOKE__"}}""",
            offlineMadi(cache),
        ).single()

        assertEquals("Z9_TEST_NONEXISTENT", line.str("groupName"))
    }

    @Test
    fun `группа с несуществующим id или без справочника не пишется`() {
        val cache = CacheService(SimpleMeterRegistry())
        cache.seed("groups", listOf(Group(9959, "Z9_TEST_NONEXISTENT")))
        val event = """{"kind":"event","app":"webapp","anonymousId":"smoke-test","name":"__SMOKE__",""" +
            """"extra":{"groupId":99599,"groupName":"__SMOKE__","lang":"ru"}}"""

        for (line in log(event, offlineMadi(cache)) + log(event)) {
            assertNull(line.str("groupId"))
            assertNull(line.str("groupName"))
            assertEquals("ru", line.str("lang"))
        }
    }

    @Test
    fun `имя без id проходит, только если такая заочная группа есть`() {
        val zaoch = setOf("Z9_TEST_NONEXISTENT")
        val lines = log(
            """{"kind":"event","app":"webapp","anonymousId":"smoke-test","name":"__SMOKE__",""" +
                """"extra":{"groupName":"Z9_TEST_NONEXISTENT","extramural":true}},""" +
                """{"kind":"event","app":"webapp","anonymousId":"smoke-test","name":"__SMOKE__",""" +
                """"extra":{"groupName":"__SMOKE__","extramural":true}}""",
            zaochGroups = zaoch,
        )

        assertEquals(listOf("Z9_TEST_NONEXISTENT", null), lines.map { it.str("groupName") })
    }

    @Test
    fun `обращение из формы ошибки — текст в сообщении, снимок в stackTrace`() {
        val line = log(
            """{"kind":"event","app":"webapp","appVersion":"__SMOKE__","anonymousId":"smoke-test",""" +
                """"name":"bug_report","screen":"__SMOKE__","errorMessage":"__SMOKE__ text",""" +
                """"stackTrace":"__SMOKE__ snapshot"}"""
        ).single()

        assertEquals(standardKeys + setOf("kind", "app", "appVersion", "anonymousId", "name", "screen", "stackTrace"), line.keys)
        assertEquals("__SMOKE__ text", line.str("msg"))
        assertEquals("bug_report", line.str("name"))
        assertEquals("__SMOKE__ snapshot", line.str("stackTrace"))
    }

    @Test
    fun `у ошибки стектрейс сохраняется`() {
        val line = log(
            """{"kind":"error","app":"android","anonymousId":"smoke-test",""" +
                """"errorClass":"java.lang.IllegalStateException","errorMessage":"__SMOKE__ boom",""" +
                """"stackTrace":"__SMOKE__ at"}"""
        ).single()

        assertEquals(standardKeys + setOf("kind", "app", "anonymousId", "errorClass", "stackTrace"), line.keys)
        assertEquals("__SMOKE__ boom", line.str("msg"))
        assertEquals("__SMOKE__ at", line.str("stackTrace"))
    }

    @Test
    fun `у обычного события stackTrace отбрасывается`() {
        val line = log(
            """{"kind":"event","app":"webapp","anonymousId":"smoke-test","name":"__SMOKE__",""" +
                """"stackTrace":"__SMOKE__ at"}"""
        ).single()

        assertNull(line["stackTrace"])
        assertEquals(standardKeys + setOf("kind", "app", "anonymousId", "name"), line.keys)
    }

    private fun routeLog(to: String, stats: String = "&stats=1"): List<JsonObject> = captureLog("AppEvents") {
        testApplication {
            application {
                configureSerialization()
                install(RateLimit) { perIp("nav-route") }
                routing { navigationRoutes(NavigationService.fromClasspath("nav-fixture")) }
            }
            client.get("/api/navigation/route?from=room-101-glk&to=${to.encodeURLParameter()}&client=web$stats")
        }
    }

    @Test
    fun `из ненайденной точки маршрута личное вырезается, без согласия она не пишется`() {
        assertEquals("тир [номер] [почта]", routeLog("тир +7 (916) 123-45-67 ivan@mail.ru").single().str("navTo"))
        assertEquals("кабинет [почта]", routeLog("кабинет" + " ".repeat(50) + "ivanov@mail.ru").single().str("navTo"))
        assertEquals("", routeLog("а".repeat(400)).single().str("navTo"))
        assertEquals(emptyList(), routeLog("тир", stats = ""))
    }

    @Test
    fun `неудачный резолв навигации пишется событием сервера`() {
        val lines = routeLog("403л")

        assertEquals(1, lines.size, lines.toString())
        val line = lines[0]
        assertEquals(standardKeys + setOf("kind", "app", "name", "navTo", "navExpectedId"), line.keys)
        assertEquals("nav_pattern_match_no_graph", line.str("msg"))
        assertEquals("server", line.str("app"))
        assertEquals("403л", line.str("navTo"))
        assertEquals("room-403-lab", line.str("navExpectedId"))
        assertNull(line["navFrom"])
    }
}
