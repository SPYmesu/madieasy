package su.spyme.madieasy.data.repository

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respondOk
import io.ktor.client.engine.mock.toByteArray
import kotlinx.coroutines.runBlocking
import su.spyme.madieasy.data.model.Group
import su.spyme.madieasy.data.network.MadiApi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ScheduleRepositoryTest {

    private val groupA = Group(1, "1бАБ1")
    private val groupB = Group(2, "2бВВ2")

    private fun newRepo(
        store: TestStore,
        html: String = "<table></table>",
        onRequest: suspend (gpId: Int) -> Unit = {},
    ): ScheduleRepository {
        val engine = MockEngine { request ->
            val gpId = Regex("gp_id=(\\d+)").find(request.body.toByteArray().decodeToString())!!.groupValues[1].toInt()
            onRequest(gpId)
            respondOk(html)
        }
        return ScheduleRepository(MadiApi(HttpClient(engine)), store.dataStore)
    }

    // День только с полнодневным занятием — самое короткое непустое расписание.
    private val cachedJson = """{"group":{"id":1,"name":"1бАБ1"},"schedule":{"days":[{"dayOfWeek":"Понедельник","lessons":[],"allDay":[{"title":"Самостоятельная работа","frequency":"WEEKLY"}]}]},"cachedAt":123}"""

    @Test
    fun emptyAnswerDoesNotOverwriteNonEmptyCache() = runBlocking {
        TestStore().use { store ->
            store.put("cached_schedule", cachedJson)
            val repo = newRepo(store)
            repo.saveSelectedGroup(groupA)

            val result = runCatching { repo.refreshSchedule(groupA.id) }

            val cached = repo.getCachedSchedule()
            assertEquals(123L, cached?.cachedAt)
            assertEquals(1, cached?.schedule?.days?.size)
            // Вызывающий узнаёт, что свежих данных нет, и показывает кэш как устаревший.
            assertTrue(result.isFailure)
        }
    }

    @Test
    fun emptyAnswerWithoutCacheIsReturnedAndCached() = runBlocking {
        TestStore().use { store ->
            val repo = newRepo(store)
            repo.saveSelectedGroup(groupA)

            val result = repo.refreshSchedule(groupA.id)

            assertTrue(result.days.isEmpty())
            assertTrue(repo.getCachedSchedule()!!.schedule.days.isEmpty())
        }
    }

    @Test
    fun emptyAnswerForAnotherGroupReplacesCache() = runBlocking {
        TestStore().use { store ->
            store.put("cached_schedule", cachedJson)
            val repo = newRepo(store)
            repo.saveSelectedGroup(groupB)

            val result = repo.refreshSchedule(groupB.id)

            assertTrue(result.days.isEmpty())
            assertEquals(groupB, repo.getCachedSchedule()?.group)
        }
    }

    @Test
    fun cacheBelongsToRequestedGroupWhenSelectionChangesDuringRequest() = runBlocking {
        TestStore().use { store ->
            store.put("cached_groups", """[{"id":1,"name":"1бАБ1"},{"id":2,"name":"2бВВ2"}]""")
            lateinit var repo: ScheduleRepository
            repo = newRepo(store, onRequest = { gpId -> if (gpId == groupA.id) repo.saveSelectedGroup(groupB) })
            repo.saveSelectedGroup(groupA)

            repo.refreshSchedule(groupA.id)

            assertEquals(groupA, repo.getCachedSchedule()?.group)
        }
    }

    @Test
    fun cacheIsWrittenForSelectedGroupOnPlainRefresh() = runBlocking {
        TestStore().use { store ->
            val repo = newRepo(store)
            repo.saveSelectedGroup(groupB)

            repo.refreshSchedule(groupB.id)

            assertEquals(groupB, repo.getCachedSchedule()?.group)
        }
    }

    @Test
    fun cacheIsNotWrittenForGroupWeDoNotKnow() = runBlocking {
        TestStore().use { store ->
            val repo = newRepo(store)
            repo.saveSelectedGroup(groupB)

            repo.refreshSchedule(777)

            assertNull(repo.getCachedSchedule())
        }
    }
}
