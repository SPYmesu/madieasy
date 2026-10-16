package su.spyme.madieasy.data.network

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respondError
import io.ktor.client.engine.mock.respondOk
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.runBlocking
import su.spyme.madieasy.data.model.StudyForm
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.test.fail

class ReserveApiTest {

    private var clock = 0L
    private fun reserveApi(engine: MockEngine = MockEngine { respondError(HttpStatusCode.ServiceUnavailable) }) =
        ReserveApi(HttpClient(engine), "https://reserve.test", now = { clock })

    private val madiDown = MadiNetworkException(IOException("timeout"))

    @Test
    fun `МАДИ ответил — резерв не трогаем`() = runBlocking {
        val api = reserveApi()
        assertEquals("madi", api.madiOr({ fail("резерв не нужен") }) { "madi" })
        assertFalse(api.madiDown.value)
    }

    @Test
    fun `МАДИ не ответил — берём резерв и какое-то время не ждём МАДИ`() = runBlocking {
        val api = reserveApi()
        var madiCalls = 0
        suspend fun load() = api.madiOr({ "reserve" }) { madiCalls++; throw madiDown }

        assertEquals("reserve", load())
        assertTrue(api.madiDown.value)
        assertEquals("reserve", load())
        assertEquals(1, madiCalls)

        clock += ReserveApi.MADI_RETRY_MS
        assertEquals("madi", api.madiOr({ "reserve" }) { "madi" })
        assertFalse(api.madiDown.value)
    }

    @Test
    fun `не ответил и резерв — наверх уходит ошибка МАДИ`() = runBlocking {
        val api = reserveApi()
        val e = runCatching { api.madiOr<String>({ error("сервер лежит") }) { throw madiDown } }.exceptionOrNull()
        assertSame(madiDown, e)
    }

    @Test
    fun `ответ 4xx от МАДИ — не повод идти на резерв`() = runBlocking {
        val api = reserveApi()
        val notFound = MadiApiException("HTTP 404", 404)
        val e = runCatching { api.madiOr({ "reserve" }) { throw notFound } }.exceptionOrNull()
        assertSame(notFound, e)
        assertFalse(api.madiDown.value)
    }

    @Test
    fun `выбор для календаря с сервера раскладывается в модель приложения`() = runBlocking {
        val body = """{"years":[{"id":30,"displayName":"2026-2027"}],"forms":[{"id":1,"name":"DAY"},{"id":9,"name":"?"}],""" +
            """"specialties":[{"id":5,"displayName":"Автомобили"}],"courses":[1,2]}"""
        val selectors = reserveApi(MockEngine { respondOk(body) }).calendarSelectors(2)
        assertEquals(listOf(StudyForm.DAY), selectors.forms)
        assertEquals(listOf(1, 2), selectors.courses)
        assertEquals(30, selectors.years.single().id)
    }
}
