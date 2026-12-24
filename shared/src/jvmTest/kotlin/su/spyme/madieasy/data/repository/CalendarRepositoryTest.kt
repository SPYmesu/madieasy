package su.spyme.madieasy.data.repository

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.respondError
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.runBlocking
import su.spyme.madieasy.data.network.MadiApi
import su.spyme.madieasy.data.network.ReserveApi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CalendarRepositoryTest {

    @Test
    fun viewingAnotherGroupKeepsOwnCalendar() = runBlocking {
        TestStore().use { store ->
            val selectors = """{"years":[{"id":26,"displayName":"2026"}],"forms":[{"id":1}],"specialties":[{"id":7,"displayName":"0903 - бИВТ - Z9"}],"courses":[1]}"""
            val calendar = """{"meta":{"standard":"Z9","level":"","year":"","form":"","course":1,"semester1Start":null,"semester2Start":null},"holidays":[],"semesters":[]}"""
            val reserve = ReserveApi(
                HttpClient(MockEngine { request ->
                    val body = if (request.url.encodedPath.endsWith("/selectors")) selectors else calendar
                    respond(body, headers = headersOf(HttpHeaders.ContentType, "application/json"))
                }),
                "https://reserve.test",
            ) { 0L }
            val madi = MadiApi(HttpClient(MockEngine { respondError(HttpStatusCode.BadGateway) }))
            val repo = CalendarRepository(madi, store.dataStore, reserve)

            assertEquals("Z9", repo.findCalendar("1бИВТ1")?.meta?.standard)
            assertNull(repo.getCachedCalendar())

            // Автонастройка своей группы идёт тем же путём, но график сохраняет.
            assertTrue(repo.tryAutoSetup("1бИВТ1"))
            assertEquals("Z9", repo.getCachedCalendar()?.calendar?.meta?.standard)
        }
    }
}
