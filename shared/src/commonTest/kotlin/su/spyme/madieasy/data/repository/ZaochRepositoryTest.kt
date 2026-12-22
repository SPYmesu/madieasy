package su.spyme.madieasy.data.repository

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import kotlinx.coroutines.test.runTest
import su.spyme.madieasy.data.model.madiToday
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails

class ZaochRepositoryTest {
    @Test
    fun failedRefreshKeepsLoadedLessonsReadable() = runTest {
        var online = true
        var requests = 0
        val year = madiToday().let { if (it.monthNumber >= 8) it.year else it.year - 1 }
        val client = HttpClient(MockEngine { request ->
            requests++
            if (!online) error("нет сети")
            respond(
                if (!request.url.encodedPath.endsWith("index.json")) TABLE
                else """{"generatedAt":"","sections":{"17":{"kind":"","what":"","year":"$year-${year + 1}","periods":{}}}}""",
            )
        })
        val repo = ZaochRepository(client, "https://example.test")
        val load: suspend (Boolean) -> List<String> = { fresh ->
            repo.getLessons(listOf("17"), "Z9_TEST_NONEXISTENT", fresh).map { it.subject }
        }
        val loaded = load(false)
        assertEquals(listOf("Химия", "Химия"), loaded)
        assertEquals(3, requests) // индекс и таблицы двух периодов
        load(false)
        assertEquals(3, requests)

        online = false
        assertFails { load(true) }
        // Обновить не вышло, но загруженное раньше читается без сети.
        requests = 0
        assertEquals(loaded, load(false))
        assertEquals(0, requests)

        online = true
        load(true)
        assertEquals(3, requests)
    }

    private companion object {
        const val TABLE = """{"Z9_TEST_NONEXISTENT":[["Дата","Время","Предмет","Преподаватель","Аудитория"],["12.10.2026","10:00","Химия","","101"]]}"""
    }
}
