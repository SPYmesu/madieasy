package su.spyme.madieasy.server.navigation

import io.ktor.client.call.body
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation as ClientContentNegotiation
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.http.encodeURLParameter
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.install
import io.ktor.server.plugins.ratelimit.RateLimit
import su.spyme.madieasy.server.plugins.perIp
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import su.spyme.madieasy.data.network.MadiNetworkException
import su.spyme.madieasy.server.cache.CacheService
import su.spyme.madieasy.server.navigation.model.RouteResponse
import su.spyme.madieasy.server.navigation.model.Step
import su.spyme.madieasy.server.plugins.configureSerialization
import java.util.concurrent.atomic.AtomicLong
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.hours

class NavigationRoutesTest {

    private val service = NavigationService.fromClasspath("nav-fixture")
    private val lenient = Json { ignoreUnknownKeys = true }

    @Test
    fun `GET buildings отдаёт каталог в прежней форме`() = testApplication {
        configureWithRateLimit(service)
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

    /** Гейт демо-фазы: без `client=web` (и с любым другим клиентом) навигация отвечает 404. */
    @Test
    fun `все эндпоинты кроме qr закрыты гейтом client=web`() = testApplication {
        configureWithRateLimit(service)
        val paths = listOf(
            "/api/navigation/buildings",
            "/api/navigation/graph?building=glk&floor=1",
            "/api/navigation/known?room=101",
            "/api/navigation/search?q=101",
            "/api/navigation/route?from=room-101-glk&to=room-102-glk",
            "/api/navigation/room?id=101",
            "/api/navigation/pois",
        )
        for (path in paths) {
            val sep = if ('?' in path) '&' else '?'
            assertEquals(HttpStatusCode.OK, client.get("$path${sep}client=web").status, "с client=web: $path")
            assertEquals(HttpStatusCode.NotFound, client.get(path).status, "без client: $path")
            assertEquals(HttpStatusCode.NotFound, client.get("$path${sep}client=android").status, "client=android: $path")
        }
    }

    @Test
    fun `поиск не ждёт медленный справочник и не обрывает его загрузку`() = testApplication {
        val time = AtomicLong(1_000_000)
        val cache = CacheService(SimpleMeterRegistry()) { time.get() }
        // МАДИ не ответил, минута прошла: загрузка из поиска станет пробной.
        assertFailsWith<MadiNetworkException> {
            cache.getOrLoad<String>("other", 1.hours) { throw MadiNetworkException(RuntimeException("таймаут")) }
        }
        time.addAndGet(61_000)
        val loaded = CompletableDeferred<Unit>()
        application {
            configureSerialization()
            install(RateLimit) { perIp("nav-route") }
            routing {
                navigationRoutes(service) {
                    cache.getOrLoad("teachers", 1.hours) { delay(2_500); listOf("Тестов П.И.") }
                        .map { SchedulePerson(it) }.also { loaded.complete(Unit) }
                }
            }
        }
        assertEquals(HttpStatusCode.OK, client.get("/api/navigation/search?q=${"тестов".encodeURLParameter()}&client=web").status)
        assertFalse(loaded.isCompleted)
        withTimeout(5_000) { loaded.await() }
        // Справочник остался в кэше, и МАДИ больше не считается лежащим: другой ключ грузится.
        assertEquals(listOf("Тестов П.И."), cache.getOrLoad("teachers", 1.hours) { error("загрузка повторилась") })
        assertEquals("неделя", cache.getOrLoad("week", 1.hours) { "неделя" })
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

    /**
     * 101 → 201 по лестнице. Пешком по 1 этажу: 4 + 16 + 10 + 12 + 4 = 46 м до лестницы,
     * по 2 этажу столько же до комнаты; лестница — 3.5 м высоты и 15 с.
     * Метры: 46 + 3.5 + 46 = 95.5 → 96. Секунды: 92 / 1.3 + 15 = 85.8 → 86.
     */
    @Test
    fun `GET route отдаёт маршрут по лестнице с точными шагами и длинами`() = testApplication {
        configureWithRateLimit(service)
        val response = client.get("/api/navigation/route?from=room-101-glk&to=room-201-glk&client=web")
        assertEquals(HttpStatusCode.OK, response.status)
        val route = lenient.decodeFromString<RouteResponse>(response.bodyAsText())

        assertEquals("room-101-glk", route.from.id)
        assertEquals("room-201-glk", route.to.id)
        assertEquals(96, route.totalMeters)
        assertEquals(86, route.etaSeconds)
        assertEquals(1, route.etaMinutes)
        assertEquals("stairs", route.vertical)
        assertEquals(
            listOf(
                Step(kind = "start", node = "room-101-glk", building = "glk", floor = 1),
                Step(kind = "walk", to = "stairs-glk-a:1", building = "glk", floor = 1, lengthM = 46.0),
                Step(kind = "stairs", node = "stairs-glk-a", building = "glk", fromFloor = 1, toFloor = 2, direction = "up"),
                Step(kind = "walk", to = "room-201-glk", building = "glk", floor = 2, lengthM = 46.0),
                Step(kind = "arrive", node = "room-201-glk"),
            ),
            route.steps,
        )
        assertEquals(setOf("glk:1", "glk:2"), route.polylineByFloor.keys)
    }

    /**
     * Второй вариант — лифтом: 42 + 9 + 4 = 55 м пешком до шахты и столько же после,
     * кабина — 3.5 м и 30 + 5 = 35 с. Метры: 55 + 3.5 + 55 = 113.5 → 114.
     * Секунды: 110 / 1.3 + 35 = 119.6 → 120.
     */
    @Test
    fun `GET route отдаёт второй вариант лифтом с точными шагами и длинами`() = testApplication {
        configureWithRateLimit(service)
        val route = lenient.decodeFromString<RouteResponse>(
            client.get("/api/navigation/route?from=room-101-glk&to=room-201-glk&client=web").bodyAsText(),
        )

        val alternative = route.alternative!!
        assertNull(alternative.alternative)
        assertEquals("elevator", alternative.vertical)
        assertEquals(114, alternative.totalMeters)
        assertEquals(120, alternative.etaSeconds)
        assertEquals(
            listOf(
                Step(kind = "start", node = "room-101-glk", building = "glk", floor = 1),
                Step(kind = "walk", to = "elev-glk-a:1", building = "glk", floor = 1, lengthM = 55.0),
                Step(kind = "elevator", node = "elev-glk-a", building = "glk", fromFloor = 1, toFloor = 2, direction = "up"),
                Step(kind = "walk", to = "room-201-glk", building = "glk", floor = 2, lengthM = 55.0),
                Step(kind = "arrive", node = "room-201-glk"),
            ),
            alternative.steps,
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

    /** На один этаж лестница быстрее лифта (86 с против 120 с): без флага маршрут шёл бы по ней. */
    @Test
    fun `GET route с accessible=true идёт лифтом и не предлагает лестницу`() = testApplication {
        configureWithRateLimit(service)
        val response = client.get("/api/navigation/route?from=room-101-glk&to=room-201-glk&accessible=true&client=web")
        assertEquals(HttpStatusCode.OK, response.status)
        val route = lenient.decodeFromString<RouteResponse>(response.bodyAsText())

        assertEquals("elevator", route.vertical)
        assertEquals(114, route.totalMeters)
        assertEquals(120, route.etaSeconds)
        assertTrue(route.steps.none { it.kind == "stairs" }, "лестница в доступном маршруте: ${route.steps}")
        assertNull(route.alternative, "вариант с лестницей недоступному маршруту не предлагается")
    }

    @Test
    fun `GET route с accessible=true обходит лестницу и там, где лифт не возит`() = testApplication {
        configureWithRateLimit(service)
        // Вниз лифт не ездит; без лестниц остаётся переход в НК и двор, этаж он не меняет.
        val route = lenient.decodeFromString<RouteResponse>(
            client.get("/api/navigation/route?from=room-201-glk&to=room-101-glk&accessible=true&client=web").bodyAsText(),
        )
        assertNull(route.vertical)
        assertTrue(route.steps.none { it.kind == "stairs" || it.kind == "elevator" }, "${route.steps}")
    }

    @Test
    fun `GET route без доступного пути возвращает 404 no_path`() = testApplication {
        configureWithRateLimit(service)
        // В НК на 2 этаж ведёт только лестница. Без флага маршрут есть.
        val open = client.get("/api/navigation/route?from=room-101-nk&to=room-201-nk&client=web")
        assertEquals(HttpStatusCode.OK, open.status)

        val response = client.get("/api/navigation/route?from=room-101-nk&to=room-201-nk&accessible=true&client=web")
        assertEquals(HttpStatusCode.NotFound, response.status)
        val body = response.bodyAsText().let(Json::parseToJsonElement).jsonObject
        assertEquals("no_path", body["code"]!!.jsonPrimitive.content)
    }

    /**
     * Ход по двору от входа ГК ко входу лаборатории идёт по шестнадцати рёбрам, но шагов на нём два:
     * двор и последнее ребро ко входу (у узла корпус lab, у дворовых корпуса нет).
     * Двор: 1+3+15+14+9+5+4+28+20+6+7+18+9 (до yard-13) = 139, плюс 4+23 (до yard-15) = 166 м.
     * Последнее ребро — 13 м.
     */
    @Test
    fun `GET route склеивает рёбра двора в один шаг`() = testApplication {
        configureWithRateLimit(service)
        val route = lenient.decodeFromString<RouteResponse>(
            client.get("/api/navigation/route?from=main-entrance-glk&to=main-entrance-lab&client=web").bodyAsText(),
        )

        assertEquals(
            listOf(
                Step(kind = "start", node = "main-entrance-glk", building = "glk", floor = 1),
                Step(kind = "walk", to = "yard-15", outdoor = true, lengthM = 166.0),
                Step(kind = "walk", to = "main-entrance-lab", building = "lab", floor = 1, outdoor = true, lengthM = 13.0),
                Step(kind = "arrive", node = "main-entrance-lab"),
            ),
            route.steps,
        )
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
    fun `GET route без from возвращает 400 invalid_room`() = testApplication {
        configureWithRateLimit(service)
        val response = client.get("/api/navigation/route?to=room-201-glk&client=web")
        assertEquals(HttpStatusCode.BadRequest, response.status)
        val body = response.bodyAsText().let(Json::parseToJsonElement).jsonObject
        assertEquals("invalid_room", body["code"]!!.jsonPrimitive.content)
        assertEquals("from", body["unresolved"]!!.jsonPrimitive.content)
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
            configureSerialization()
            install(RateLimit) { perIp("nav-route") }
            routing { navigationRoutes(svc) }
        }
    }
}
