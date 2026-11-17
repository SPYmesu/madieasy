package su.spyme.madieasy.server.api

import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.server.application.install
import io.ktor.server.plugins.ratelimit.RateLimit
import io.ktor.server.routing.routing
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import io.ktor.http.contentType
import io.micrometer.core.instrument.MeterRegistry
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import kotlinx.serialization.json.jsonPrimitive
import su.spyme.madieasy.server.captureLog
import su.spyme.madieasy.server.offlineMadi
import su.spyme.madieasy.server.plugins.configureSerialization
import su.spyme.madieasy.server.plugins.perIp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class EventsRouteTest {

    private fun ApplicationTestBuilder.events(registry: MeterRegistry) {
        application {
            configureSerialization()
            install(RateLimit) { perIp("app-events") }
            routing { eventsRoutes(registry, offlineMadi()) }
        }
    }

    private suspend fun ApplicationTestBuilder.send(events: List<String>) {
        // Пачками по 50 — предел одного запроса.
        events.chunked(50).forEach { batch ->
            client.post("/api/_events") {
                contentType(ContentType.Application.Json)
                setBody(batch.joinToString(",", "[", "]"))
            }
        }
    }

    /** Различные значения лейбла [tag] у всех счётчиков [meter]. */
    private fun MeterRegistry.labelValues(meter: String, tag: String): Set<String> =
        find(meter).counters().mapNotNull { it.id.getTag(tag) }.toSet()

    private fun MeterRegistry.total(meter: String): Double = find(meter).counters().sumOf { it.count() }

    // Метрика не должна расти от выдумок клиента. Точный предел — выбор реализации;
    // контракт: из тысячи разных значений в Prometheus попадает не больше нескольких сотен.
    private val seriesBound = 300

    @Test
    fun `чужое значение app не попадает в лог`() {
        val lines = captureLog("AppEvents") {
            testApplication {
                events(SimpleMeterRegistry())
                send(listOf("""{"kind":"event","app":"evil","anonymousId":"smoke-test","name":"__SMOKE__"}"""))
            }
        }

        val line = lines.single()
        assertEquals("unknown", line["app"]?.jsonPrimitive?.content)
        assertFalse("evil" in line.toString(), line.toString())
    }

    @Test
    fun `известные значения app доходят до лога как есть`() {
        val lines = captureLog("AppEvents") {
            testApplication {
                events(SimpleMeterRegistry())
                send(listOf("android", "ios", "webapp").map { """{"kind":"event","app":"$it","anonymousId":"smoke-test","name":"__SMOKE__"}""" })
            }
        }

        assertEquals(listOf("android", "ios", "webapp"), lines.map { it["app"]?.jsonPrimitive?.content })
    }

    @Test
    fun `тысяча разных имён событий не раздувает метрику`() {
        val registry = SimpleMeterRegistry()
        testApplication {
            events(registry)
            send(listOf("""{"kind":"event","app":"webapp","name":"app_started"}""") +
                (1..1000).map { """{"kind":"event","app":"webapp","name":"__SMOKE__$it"}"""})
        }

        val names = registry.labelValues("app_events_total", "name")
        assertTrue(names.size <= seriesBound, "серий ${names.size}")
        assertTrue("app_started" in names, "известное имя потеряно: $names")
        assertEquals(1001.0, registry.total("app_events_total"), "события не должны теряться из счёта")
    }

    @Test
    fun `тысяча разных классов ошибок не раздувает метрику`() {
        val registry = SimpleMeterRegistry()
        testApplication {
            events(registry)
            send(listOf("""{"kind":"error","app":"android","errorClass":"java.lang.IllegalStateException"}""") +
                (1..1000).map { """{"kind":"error","app":"android","errorClass":"__SMOKE__$it"}""" })
        }

        val classes = registry.labelValues("app_errors_total", "error_class")
        assertTrue(classes.size <= seriesBound, "серий ${classes.size}")
        assertTrue("java.lang.IllegalStateException" in classes, classes.toString())
        assertEquals(1001.0, registry.total("app_errors_total"))
    }

    @Test
    fun `тысяча разных экранов не раздувает метрику`() {
        val registry = SimpleMeterRegistry()
        testApplication {
            events(registry)
            send(listOf("""{"kind":"event","app":"webapp","name":"x","screen":"Schedule"}""") +
                (1..1000).map { """{"kind":"event","app":"webapp","name":"x","screen":"__SMOKE__$it"}""" })
        }

        val screens = registry.labelValues("app_events_total", "screen")
        assertTrue(screens.size <= seriesBound, "серий ${screens.size}")
        assertTrue("Schedule" in screens, screens.toString())
    }

    @Test
    fun `тысяча разных версий приложения не раздувает метрику`() {
        val registry = SimpleMeterRegistry()
        testApplication {
            events(registry)
            send(listOf("""{"kind":"event","app":"webapp","name":"x","appVersion":"1.0.0"}""") +
                (1..1000).map { """{"kind":"event","app":"webapp","name":"x","appVersion":"__SMOKE__$it"}""" })
        }

        val versions = registry.labelValues("app_events_total", "app_version")
        assertTrue(versions.size <= seriesBound, "серий ${versions.size}")
        assertTrue("1.0.0" in versions, versions.toString())
    }

    @Test
    fun `обращение из формы ошибки сохраняет снимок, даже если имён событий накопилось много`() {
        val lines = captureLog("AppEvents") {
            testApplication {
                events(SimpleMeterRegistry())
                send((1..400).map { """{"kind":"event","app":"webapp","name":"__SMOKE__$it"}""" } +
                    """{"kind":"event","app":"webapp","name":"bug_report","errorMessage":"__SMOKE__","stackTrace":"__SMOKE__ snapshot"}""")
            }
        }

        assertEquals("__SMOKE__ snapshot", lines.last()["stackTrace"]?.jsonPrimitive?.content)
    }

    @Test
    fun `с одного адреса за сутки в рейтинг идут не больше max разных id`() {
        var clock = 0L
        val ids = IdsPerAddress(max = 2) { clock }

        assertTrue(ids.allow("1.2.3.4", "a"))
        assertTrue(ids.allow("1.2.3.4", "b"))
        assertFalse(ids.allow("1.2.3.4", "c"))
        assertTrue(ids.allow("1.2.3.4", "a"), "уже засчитанный id проходит и дальше")
        assertTrue(ids.allow("5.6.7.8", "c"), "у другого адреса свой счёт")
        assertEquals(2, (1..10).count { ids.allow("127.0.0.1", "x$it") }, "loopback считается как любой адрес")

        clock += 86_400_000
        assertTrue(ids.allow("1.2.3.4", "c"), "наутро счёт заново")
    }
}
