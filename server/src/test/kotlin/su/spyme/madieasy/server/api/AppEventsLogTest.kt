package su.spyme.madieasy.server.api

import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.AppenderBase
import ch.qos.logback.core.OutputStreamAppender
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.server.application.install
import io.ktor.server.plugins.ratelimit.RateLimit
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.slf4j.LoggerFactory
import su.spyme.madieasy.data.model.Group
import su.spyme.madieasy.data.network.MadiApi
import su.spyme.madieasy.server.cache.CacheService
import su.spyme.madieasy.server.navigation.NavigationService
import su.spyme.madieasy.server.navigation.navigationRoutes
import su.spyme.madieasy.server.plugins.configureSerialization
import su.spyme.madieasy.server.plugins.perIp
import su.spyme.madieasy.server.service.HttpClientFactory
import su.spyme.madieasy.server.service.MadiService
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.hours

/**
 * Строки лога `AppEvents` в том виде, в каком их пишет боевой энкодер
 * logback: поля события лежат на верхнем уровне JSON — по ним Loki
 * разбирает `| json`, и по ним же строятся панели Grafana.
 */
class AppEventsLogTest {

    private val standardKeys = setOf("ts", "@version", "msg", "logger", "thread", "level", "level_value", "service")

    @Test
    fun `события клиента ложатся в лог плоскими полями`() {
        val cache = CacheService(SimpleMeterRegistry())
        runBlocking { cache.getOrLoad("groups", 1.hours) { listOf(Group(9959, "Z9_TEST_NONEXISTENT")) } }
        val service = MadiService(MadiApi(HttpClientFactory.create(emptyList())), cache, SimpleMeterRegistry())

        val lines = captureAppEvents {
            testApplication {
                application {
                    configureSerialization()
                    install(RateLimit) { perIp("app-events") }
                    routing { eventsRoutes(SimpleMeterRegistry(), service) }
                }
                client.post("/api/_events") {
                    contentType(ContentType.Application.Json)
                    setBody(
                        """[{"kind":"event","app":"webapp","appVersion":"__SMOKE__","anonymousId":"smoke-test",""" +
                            """"name":"bug_report","screen":"__SMOKE__","errorMessage":"__SMOKE__ text",""" +
                            """"stackTrace":"__SMOKE__ snapshot",""" +
                            """"extra":{"groupId":9959,"groupName":"#9959","lang":"ru","notAllowed":"x"}},""" +
                            """{"kind":"error","app":"android","anonymousId":"smoke-test",""" +
                            """"errorClass":"java.lang.IllegalStateException","errorMessage":"__SMOKE__ boom",""" +
                            """"stackTrace":"__SMOKE__ at"}]"""
                    )
                }
            }
        }

        assertEquals(2, lines.size, lines.toString())
        val report = lines[0]
        assertEquals(
            standardKeys + setOf(
                "kind", "app", "appVersion", "anonymousId", "name", "screen", "stackTrace",
                "groupId", "groupName", "lang",
            ),
            report.keys,
        )
        assertEquals("__SMOKE__ text", report.str("msg"))
        assertEquals("AppEvents", report.str("logger"))
        assertEquals("bug_report", report.str("name"))
        assertEquals("__SMOKE__ snapshot", report.str("stackTrace"))
        assertEquals("9959", report.str("groupId"))
        assertEquals("Z9_TEST_NONEXISTENT", report.str("groupName"))

        val error = lines[1]
        assertEquals(
            standardKeys + setOf("kind", "app", "anonymousId", "errorClass", "stackTrace"),
            error.keys,
        )
        assertEquals("__SMOKE__ boom", error.str("msg"))
        assertEquals("__SMOKE__ at", error.str("stackTrace"))
    }

    @Test
    fun `неудачный резолв навигации пишется событием сервера`() {
        val service = NavigationService.fromClasspath("navigation")
        val lines = captureAppEvents {
            testApplication {
                application {
                    configureSerialization()
                    install(RateLimit) { perIp("nav-route") }
                    routing { navigationRoutes(service) }
                }
                client.get("/api/navigation/route?from=room-101-glk&to=403л&client=web")
            }
        }

        assertEquals(1, lines.size, lines.toString())
        val line = lines[0]
        assertEquals(standardKeys + setOf("kind", "app", "name", "navTo", "navExpectedId"), line.keys)
        assertEquals("nav_pattern_match_no_graph", line.str("msg"))
        assertEquals("server", line.str("app"))
        assertEquals("403л", line.str("navTo"))
        assertEquals("room-403-lab", line.str("navExpectedId"))
        assertNull(line["navFrom"])
    }

    private fun JsonObject.str(key: String): String? = this[key]?.jsonPrimitive?.content

    /** Кодирует каждое событие логгера `AppEvents` тем же энкодером, что пишет в STDOUT. */
    @Suppress("UNCHECKED_CAST")
    private fun captureAppEvents(block: () -> Unit): List<JsonObject> {
        val logger = LoggerFactory.getLogger("AppEvents") as Logger
        val root = LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME) as Logger
        val encoder = (root.getAppender("STDOUT") as OutputStreamAppender<ILoggingEvent>).encoder
        val lines = CopyOnWriteArrayList<String>()
        val appender = object : AppenderBase<ILoggingEvent>() {
            override fun append(event: ILoggingEvent) {
                lines += encoder.encode(event).decodeToString()
            }
        }
        appender.context = logger.loggerContext
        appender.start()
        logger.addAppender(appender)
        try {
            block()
        } finally {
            logger.detachAppender(appender)
        }
        return lines.map { Json.parseToJsonElement(it).jsonObject }
    }
}
