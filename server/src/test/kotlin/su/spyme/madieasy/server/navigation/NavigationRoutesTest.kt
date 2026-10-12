package su.spyme.madieasy.server.navigation

import io.ktor.client.call.body
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation as ClientContentNegotiation
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.http.encodeURLParameter
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.install
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.plugins.ratelimit.RateLimit
import su.spyme.madieasy.server.plugins.perIp
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import su.spyme.madieasy.server.plugins.configureSerialization
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class NavigationRoutesTest {

    private val service = NavigationService.fromClasspath("navigation")

    @Test
    fun `GET buildings возвращает список корпусов`() = testApplication {
        configureWithRateLimit(service)
        val client = createClient {
            install(ClientContentNegotiation) { json() }
        }
        val response = client.get("/api/navigation/buildings?client=web")
        assertEquals(HttpStatusCode.OK, response.status)
        val body: JsonArray = response.body()
        val ids = body.map { (it as JsonObject)["id"]!!.jsonPrimitive.content }
        assertEquals(setOf("glk", "nk"), ids.toSet())
    }

    @Test
    fun `GET buildings отдаёт каталог в прежней форме`() = testApplication {
        application {
            configureSerialization()
            install(RateLimit) { perIp("nav-route") }
            routing { navigationRoutes(service) }
        }
        val body = client.get("/api/navigation/buildings?client=web").bodyAsText()
        assertEquals(
            """[{"id":"glk","name":"Главный корпус","shortName":"ГК",""" +
                """"floors":[{"num":1,"name":"1 этаж"},{"num":2,"name":"2 этаж"}],""" +
                """"entrances":[{"id":"main-entrance-glk","displayName":"Главный вход (ГК)","isMain":true}]},""" +
                """{"id":"nk","name":"Новый корпус","shortName":"НК",""" +
                """"floors":[{"num":1,"name":"1 этаж"},{"num":2,"name":"2 этаж"}],""" +
                """"entrances":[{"id":"main-entrance-nk","displayName":"Вход (НК)","isMain":true}]}]""",
            body,
        )
    }

    @Test
    fun `GET search находит кабинет по номеру`() = testApplication {
        configureWithRateLimit(service)
        val client = createClient { install(ClientContentNegotiation) { json() } }
        val response = client.get("/api/navigation/search?q=101&client=web")
        assertEquals(HttpStatusCode.OK, response.status)
        val body: JsonArray = response.body()
        val ids = body.map { (it as JsonObject)["id"]!!.jsonPrimitive.content }
        assertTrue("room-101-glk" in ids, "ожидали room-101-glk в $ids")
    }

    @Test
    fun `GET search находит место по синониму из aliases`() = testApplication {
        configureWithRateLimit(service)
        val client = createClient { install(ClientContentNegotiation) { json() } }
        val body: JsonArray = client.get("/api/navigation/search?q=актзал&client=web").body()
        val ids = body.map { (it as JsonObject)["id"]!!.jsonPrimitive.content }
        assertEquals("actovy-zal-glk", ids.firstOrNull(), "ожидали актовый зал по синониму в $ids")
    }

    @Test
    fun `GET known оставляет только кабинеты со схем`() = testApplication {
        configureWithRateLimit(service)
        val client = createClient { install(ClientContentNegotiation) { json() } }
        // 101 и актовый зал на тестовых схемах есть, 999 — нет.
        val body: JsonArray = client.get(
            "/api/navigation/known?client=web&room=101&room=999&room=${"Акт. Зал".encodeURLParameter()}"
        ).body()
        assertEquals(listOf("101", "Акт. Зал"), body.map { it.jsonPrimitive.content })
    }

    @Test
    fun `GET route возвращает маршрут со шагами и polyline`() = testApplication {
        configureWithRateLimit(service)
        val client = createClient { install(ClientContentNegotiation) { json() } }
        val response = client.get("/api/navigation/route?from=room-101-glk&to=room-201-glk&client=web")
        assertEquals(HttpStatusCode.OK, response.status)
        val body: JsonObject = response.body()

        assertEquals("room-101-glk", body["from"]!!.jsonObject["id"]!!.jsonPrimitive.content)
        assertEquals("room-201-glk", body["to"]!!.jsonObject["id"]!!.jsonPrimitive.content)

        val steps = body["steps"]!!.jsonArray
        assertTrue(steps.isNotEmpty(), "должны быть шаги")
        assertEquals("start", steps.first().jsonObject["kind"]!!.jsonPrimitive.content)
        assertEquals("arrive", steps.last().jsonObject["kind"]!!.jsonPrimitive.content)

        val polyline = body["polylineByFloor"]!!.jsonObject
        // Маршрут с 1 этажа на 2 — обе пары координат должны быть.
        assertTrue("glk:1" in polyline.keys)
        assertTrue("glk:2" in polyline.keys)

        val totalMeters = body["totalMeters"]!!.jsonPrimitive.content.toInt()
        assertTrue(totalMeters > 0)
    }

    @Test
    fun `GET route отдаёт второй вариант другим способом смены этажа`() = testApplication {
        configureWithRateLimit(service)
        val client = createClient { install(ClientContentNegotiation) { json() } }
        val body: JsonObject = client.get("/api/navigation/route?from=room-101-glk&to=room-201-glk&client=web").body()

        assertEquals("stairs", body["vertical"]!!.jsonPrimitive.content)
        val alternative = body["alternative"]!!.jsonObject
        assertEquals("elevator", alternative["vertical"]!!.jsonPrimitive.content)
        assertEquals(JsonNull, alternative["alternative"])
        assertTrue(
            alternative["etaSeconds"]!!.jsonPrimitive.content.toInt() > body["etaSeconds"]!!.jsonPrimitive.content.toInt(),
            "второй вариант не может быть быстрее основного",
        )
    }

    @Test
    fun `GET route без смены этажа или без второго способа - без альтернативы`() = testApplication {
        configureWithRateLimit(service)
        val client = createClient { install(ClientContentNegotiation) { json() } }
        val sameFloor: JsonObject = client.get("/api/navigation/route?from=room-101-glk&to=room-102-glk&client=web").body()
        assertEquals(JsonNull, sameFloor["vertical"])
        assertEquals(JsonNull, sameFloor["alternative"])

        // Лифт в фикстуре возит только вверх. Без лестниц вниз есть лишь
        // крюк через переход в НК и двор — этаж он не меняет, это не вариант.
        val down: JsonObject = client.get("/api/navigation/route?from=room-201-glk&to=room-101-glk&client=web").body()
        assertEquals("stairs", down["vertical"]!!.jsonPrimitive.content)
        assertEquals(JsonNull, down["alternative"])
    }

    @Test
    fun `GET route показывает названия входов из buildings без aliases`() = testApplication {
        configureWithRateLimit(service)
        val client = createClient { install(ClientContentNegotiation) { json() } }
        val names = mapOf(
            "main-entrance-glk" to "Главный вход (ГК)",
            "main-entrance-nk" to "Вход (НК)",
        )
        for ((from, to) in listOf(
            "main-entrance-glk" to "main-entrance-nk",
            "main-entrance-nk" to "main-entrance-glk",
        )) {
            val response = client.get("/api/navigation/route?from=$from&to=$to&client=web")
            assertEquals(HttpStatusCode.OK, response.status)
            val body: JsonObject = response.body()
            for ((endpoint, id) in listOf("from" to from, "to" to to)) {
                val room = body[endpoint]!!.jsonObject
                assertEquals(id, room["id"]!!.jsonPrimitive.content)
                assertEquals(names[id], room["displayName"]!!.jsonPrimitive.content)
                assertEquals(names[id], room["canonicalName"]!!.jsonPrimitive.content)
            }
        }
    }

    @Test
    fun `GET route без from возвращает 400`() = testApplication {
        configureWithRateLimit(service)
        val client = createClient { install(ClientContentNegotiation) { json() } }
        val response = client.get("/api/navigation/route?to=room-201-glk&client=web")
        assertEquals(HttpStatusCode.BadRequest, response.status)
    }

    @Test
    fun `GET route с неизвестным кабинетом возвращает 400 invalid_room`() = testApplication {
        configureWithRateLimit(service)
        val client = createClient { install(ClientContentNegotiation) { json() } }
        val response = client.get("/api/navigation/route?from=мусор&to=room-201-glk&client=web")
        assertEquals(HttpStatusCode.BadRequest, response.status)
        val body: JsonObject = response.body()
        assertEquals("invalid_room", body["code"]!!.jsonPrimitive.content)
        assertEquals("from", body["unresolved"]!!.jsonPrimitive.content)
    }

    @Test
    fun `GET route с pattern-match-but-missing возвращает invalid_room`() = testApplication {
        configureWithRateLimit(service)
        val client = createClient { install(ClientContentNegotiation) { json() } }
        // 403л валиден по шаблону, но узла нет в тестовом графе.
        val response = client.get("/api/navigation/route?from=room-101-glk&to=403л&client=web")
        assertEquals(HttpStatusCode.BadRequest, response.status)
        val body: JsonObject = response.body()
        assertEquals("invalid_room", body["code"]!!.jsonPrimitive.content)
        assertEquals("to", body["unresolved"]!!.jsonPrimitive.content)
    }

    private fun io.ktor.server.testing.ApplicationTestBuilder.configureWithRateLimit(svc: NavigationService) {
        application {
            install(ContentNegotiation) { json() }
            install(RateLimit) { perIp("nav-route") }
            routing { navigationRoutes(svc) }
        }
    }
}
