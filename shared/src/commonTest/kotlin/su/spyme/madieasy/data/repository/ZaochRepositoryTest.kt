package su.spyme.madieasy.data.repository

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails

class ZaochRepositoryTest {
    @Test
    fun refreshWithoutNetworkKeepsLoadedTables() = runTest {
        var online = true
        var requests = 0
        val client = HttpClient(MockEngine {
            requests++
            if (!online) error("нет сети")
            respond("{}")
        })
        val repo = ZaochRepository(client, "https://example.test")
        repo.getTables("1", "1")
        repo.getTables("1", "1")
        assertEquals(1, requests)

        online = false
        repo.invalidate()
        assertFails { repo.getTables("1", "1") }
        // Обновить не вышло, но загруженное раньше осталось.
        assertEquals(emptyMap(), repo.getTables("1", "1"))

        online = true
        repo.invalidate()
        repo.getTables("1", "1")
        assertEquals(3, requests)
    }
}
