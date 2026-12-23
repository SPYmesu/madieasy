package su.spyme.madieasy.data.repository

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.respondError
import io.ktor.client.engine.mock.respondOk
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDate
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.atTime
import kotlinx.datetime.minus
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import su.spyme.madieasy.data.model.CachedExamSchedule
import su.spyme.madieasy.data.model.CachedSchedule
import su.spyme.madieasy.data.model.Exam
import su.spyme.madieasy.data.model.ExamScheduleState
import su.spyme.madieasy.data.model.Group
import su.spyme.madieasy.data.model.WeekType
import su.spyme.madieasy.data.model.WeekSchedule
import su.spyme.madieasy.data.model.madiToday
import su.spyme.madieasy.data.network.MadiApi
import su.spyme.madieasy.data.network.MadiApiException
import su.spyme.madieasy.data.network.ReserveApi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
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

    /** МАДИ отвечает на список групп, а расписания и экзамены отдаёт пустыми и пишет их id в [asked]. */
    private fun repoWithGroups(store: TestStore, asked: MutableList<Int>, vararg groups: Group): ScheduleRepository {
        val engine = MockEngine { request ->
            val id = Regex("gp_id=(\\d+)").find(request.body.toByteArray().decodeToString())?.groupValues?.get(1)
            id?.let { asked += it.toInt() }
            respondOk(if (id == null) groups.joinToString("") { "<li value=\"${it.id}\">${it.name}</li>" } else "<table></table>")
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

            val result = runCatching { repo.refreshSchedule(groupA) }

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

            val result = repo.refreshSchedule(groupA)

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

            val result = repo.refreshSchedule(groupB)

            assertTrue(result.days.isEmpty())
            assertEquals(groupB, repo.getCachedSchedule()?.group)
        }
    }

    @Test
    fun lateAnswerForPreviousGroupIsNotCached() = runBlocking {
        TestStore().use { store ->
            store.put("cached_groups", """[{"id":1,"name":"1бАБ1"},{"id":2,"name":"2бВВ2"}]""")
            lateinit var repo: ScheduleRepository
            repo = newRepo(store, onRequest = { gpId -> if (gpId == groupA.id) repo.saveSelectedGroup(groupB) })
            repo.saveSelectedGroup(groupA)

            repo.refreshSchedule(groupA)
            repo.saveSelectedGroup(groupA)
            repo.refreshExamSchedule(groupA)

            assertEquals(groupB, repo.getSelectedGroup())
            assertNull(repo.getCachedSchedule())
            assertNull(repo.getCachedExamSchedule())
        }
    }

    @Test
    fun scheduleOfGroupThatTookOverTheIdIsNotShown() = runBlocking {
        TestStore().use { store ->
            store.putGroups("""[{"id":1,"name":"2бВВ2"},{"id":9,"name":"1бАБ1"}]""")
            val asked = mutableListOf<Int>()
            val repo = newRepo(store, onRequest = { asked += it })
            repo.saveSelectedGroup(groupA)

            repo.refreshSchedule(groupA)

            assertEquals(listOf(9), asked)
            assertEquals(Group(9, "1бАБ1"), repo.getSelectedGroup())
        }
    }

    @Test
    fun outdatedGroupListDoesNotReplaceScheduleWithEmpty() = runBlocking {
        TestStore().use { store ->
            // В сохранённом списке id 1 у другой группы, а МАДИ говорит, что он по-прежнему наш.
            store.put("cached_groups", """[{"id":1,"name":"2бВВ2"}]""")
            val asked = mutableListOf<Int>()
            val repo = repoWithGroups(store, asked, groupA)
            repo.saveSelectedGroup(groupA)

            repo.refreshSchedule(groupA)

            assertEquals(listOf(1), asked)
        }
    }

    @Test
    fun examsOfGroupThatTookOverTheIdAreNotSaved() = runBlocking {
        TestStore().use { store ->
            val asked = mutableListOf<Int>()
            val repo = repoWithGroups(store, asked, Group(1, "2бВВ2"))
            repo.saveSelectedGroup(groupA)

            assertTrue(runCatching { repo.refreshExamSchedule(groupA) }.isFailure)
            assertTrue(repo.refreshSchedule(groupA).days.isEmpty())

            assertEquals(emptyList(), asked)
            assertNull(repo.getCachedExamSchedule())
        }
    }

    @Test
    fun examsAreLoadedUnderTheNewId() = runBlocking {
        TestStore().use { store ->
            store.putGroups("""[{"id":1,"name":"2бВВ2"},{"id":9,"name":"1бАБ1"}]""")
            val asked = mutableListOf<Int>()
            val repo = newRepo(store, onRequest = { asked += it })
            repo.saveSelectedGroup(groupA)

            repo.refreshExamSchedule(groupA)

            assertEquals(listOf(9), asked)
            assertEquals(9, repo.getCachedExamSchedule()?.groupId)
        }
    }

    @Test
    fun cachesAreRecognisedByGroupName() {
        val schedule = CachedSchedule(groupA, WeekSchedule(days = emptyList()), 1)
        val exams = CachedExamSchedule(1, ExamScheduleState.NoData, 1, groupA.name)
        val renewed = Group(9, groupA.name)
        val another = Group(1, "2бВВ2")
        assertEquals(listOf(true, false, false), listOf(renewed, another, null).map { schedule.isOf(it) })
        assertEquals(listOf(true, false, false), listOf(renewed, another, null).map { exams.isOf(it) })
        // Записано версией без имени – остаётся только id.
        assertEquals(listOf(true, false), listOf(groupA, renewed).map { exams.copy(groupName = null).isOf(it) })
    }

    @Test
    fun emptyAnswerUnderTheNewIdKeepsOwnCache() = runBlocking {
        TestStore().use { store ->
            store.put("cached_schedule", cachedJson)
            store.putGroups("""[{"id":9,"name":"1бАБ1"}]""")
            val repo = newRepo(store)
            repo.saveSelectedGroup(groupA)

            assertTrue(runCatching { repo.refreshSchedule(groupA) }.isFailure)

            assertEquals(Group(9, groupA.name), repo.getSelectedGroup())
            assertEquals(123L, repo.getCachedSchedule()?.cachedAt)
        }
    }

    @Test
    fun groupKnownOnlyToReserveIsNotGone() = runBlocking {
        TestStore().use { store ->
            // Сохранённый список старый, и новой группы в нём ещё нет, а МАДИ не отвечает.
            store.put("cached_groups", """[{"id":2,"name":"2бВВ2"}]""")
            val asked = mutableListOf<Int>()
            val repo = newRepo(store, onRequest = { asked += it })
            repo.saveSelectedGroup(groupA)

            repo.refreshSchedule(groupA)

            assertEquals(1, asked.first())
        }
    }

    @Test
    fun oldListFromReserveDoesNotBringTheOldIdBack() = runBlocking {
        TestStore().use { store ->
            // Список от МАДИ, но устаревший.
            store.putGroups("""[{"id":1,"name":"2бВВ2"},{"id":9,"name":"1бАБ1"}]""", at = 1)
            val asked = mutableListOf<String>()
            val madi = MadiApi(HttpClient(MockEngine { respondError(HttpStatusCode.BadGateway) }))
            val reserve = ReserveApi(
                HttpClient(MockEngine { request ->
                    asked += request.url.encodedPath + "?" + request.url.parameters["name"].orEmpty()
                    val body = if (request.url.encodedPath.endsWith("/groups")) """[{"id":1,"name":"1бАБ1"}]""" else """{"days":[]}"""
                    respond(body, headers = headersOf(HttpHeaders.ContentType, "application/json"))
                }),
                "https://reserve.test",
            )
            val repo = ScheduleRepository(madi, store.dataStore, reserve)
            val own = Group(9, "1бАБ1")
            repo.saveSelectedGroup(own)

            repo.refreshSchedule(own)

            assertEquals(own, repo.getSelectedGroup())
            assertTrue(asked.any { it.endsWith("/groups/9/schedule?1бАБ1") }, asked.toString())
        }
    }

    @Test
    fun reserveGroupListIsNotDownloadedOnEveryUse() = runBlocking {
        TestStore().use { store ->
            store.putGroups("""[{"id":9,"name":"1бАБ1"}]""", at = 1)
            var lists = 0
            val noExams = Json.encodeToString<ExamScheduleState>(ExamScheduleState.NoData)
            val madi = MadiApi(HttpClient(MockEngine { respondError(HttpStatusCode.BadGateway) }))
            val reserve = ReserveApi(
                HttpClient(MockEngine { request ->
                    val isList = request.url.encodedPath.endsWith("/groups")
                    if (isList) lists++
                    respond(if (isList) """[{"id":9,"name":"1бАБ1"},{"id":10,"name":"2бАБ1"}]""" else noExams,
                        headers = headersOf(HttpHeaders.ContentType, "application/json"))
                }),
                "https://reserve.test",
            )
            val repo = ScheduleRepository(madi, store.dataStore, reserve)
            val own = Group(9, "1бАБ1")
            repo.saveSelectedGroup(own)

            assertEquals(2, repo.getGroups().size)
            assertEquals(2, repo.getGroups().size)
            assertEquals(ExamScheduleState.NoData, repo.refreshExamSchedule(own))

            assertEquals(1, lists)
        }
    }

    @Test
    fun cachedWeekTypeTrustsTheCalendarFirst() = runBlocking {
        TestStore().use { store ->
            val repo = newRepo(store)
            val friday = LocalDate(2026, 10, 2)
            // Ничего не сохранено – счёт от 1 сентября.
            assertEquals(WeekType.NUMERATOR, repo.getCachedWeekTypeFor(friday))
            store.put("cached_week_type", "NUMERATOR")
            store.put("cached_week_calendar", """[{"startDay":28,"startMonth":9,"endDay":3,"endMonth":10,"type":"DENOMINATOR"}]""")
            assertEquals(WeekType.DENOMINATOR, repo.getCachedWeekTypeFor(friday))
        }
    }

    @Test
    fun idIsCheckedAgainOnceMadiIsBack() = runBlocking {
        TestStore().use { store ->
            store.putGroups("""[{"id":1,"name":"1бАБ1"}]""", at = 1)
            var madiUp = false
            var time = 1_000_000_000_000L
            val asked = mutableListOf<Int>()
            val byName = """{"days":[{"dayOfWeek":"Понедельник","lessons":[],"allDay":[{"title":"Z9","frequency":"WEEKLY"}]}]}"""
            val madi = MadiApi(HttpClient(MockEngine { request ->
                val id = Regex("gp_id=(\\d+)").find(request.body.toByteArray().decodeToString())?.groupValues?.get(1)
                if (!madiUp) return@MockEngine respondError(HttpStatusCode.BadGateway)
                id?.let { asked += it.toInt() }
                respondOk(if (id == null) """<li value="1">2бВВ2</li><li value="9">1бАБ1</li>""" else "<table></table>")
            }))
            val reserve = ReserveApi(
                HttpClient(MockEngine { request ->
                    val isList = request.url.encodedPath.endsWith("/groups")
                    respond(if (isList) """[{"id":1,"name":"1бАБ1"}]""" else byName, headers = headersOf(HttpHeaders.ContentType, "application/json"))
                }),
                "https://reserve.test",
            ) { time }
            val repo = ScheduleRepository(madi, store.dataStore, reserve) { time }
            repo.saveSelectedGroup(groupA)
            repo.getGroups()

            madiUp = true
            time += ReserveApi.MADI_RETRY_MS - 1
            repo.refreshSchedule(groupA)
            assertEquals(groupA, repo.getSelectedGroup())
            assertEquals(emptyList(), asked)

            time++
            // Таблица МАДИ здесь пустая, а в кэше пары резервного сервера: важно, по какому id спросили.
            assertFailsWith<EmptyScheduleException> { repo.refreshSchedule(groupA) }

            assertEquals(Group(9, groupA.name), repo.getSelectedGroup())
            assertEquals(setOf(9), asked.toSet())
        }
    }

    /** Список групп от МАДИ устарел, у выбранной id 1, а его уже отдали другой. */
    @Test
    fun uncheckedIdIsNeverSentToMadi() = runBlocking {
        // Вместо списка групп – сбой или заглушка с кодом 200, а расписание по id МАДИ отдаёт.
        for (stub in listOf(false, true)) for (reserveUp in listOf(true, false)) TestStore().use { store ->
            store.putGroups("""[{"id":1,"name":"1бАБ1"}]""", at = 1)
            val asked = mutableListOf<Int>()
            var lists = 0
            val madi = MadiApi(HttpClient(MockEngine { request ->
                val id = Regex("gp_id=(\\d+)").find(request.body.toByteArray().decodeToString())?.groupValues?.get(1)
                id?.let { asked += it.toInt() }
                if (id == null && !stub) respondError(HttpStatusCode.BadGateway) else respondOk("<html></html>")
            }))
            val byName = """{"days":[{"dayOfWeek":"Понедельник","lessons":[],"allDay":[{"title":"Z9","frequency":"WEEKLY"}]}]}"""
            val reserve = ReserveApi(
                HttpClient(MockEngine { request ->
                    val isList = request.url.encodedPath.endsWith("/groups")
                    if (isList) lists++
                    if (!isList && !reserveUp) respondError(HttpStatusCode.BadGateway)
                    else respond(if (isList) """[{"id":9,"name":"1бАБ1"}]""" else byName, headers = headersOf(HttpHeaders.ContentType, "application/json"))
                }),
                "https://reserve.test",
            ) { 0L }
            val repo = ScheduleRepository(madi, store.dataStore, reserve)
            repo.saveSelectedGroup(groupA)

            val result = runCatching { repo.refreshSchedule(groupA) }
            repo.getGroups()
            // Сравнение берёт группу из того же списка.
            assertEquals(reserveUp, runCatching { repo.fetchSchedule(1, groupA.name) }.isSuccess)

            assertEquals(emptyList(), asked, "stub=$stub reserveUp=$reserveUp")
            assertEquals(reserveUp, result.isSuccess)
            if (!reserveUp) assertTrue(result.exceptionOrNull() is MadiApiException)
            if (reserveUp) assertEquals(1, lists, "stub=$stub")
        }
    }

    @Test
    fun cacheIsWrittenForSelectedGroupOnPlainRefresh() = runBlocking {
        TestStore().use { store ->
            val repo = newRepo(store)
            repo.saveSelectedGroup(groupB)

            repo.refreshSchedule(groupB)

            assertEquals(groupB, repo.getCachedSchedule()?.group)
        }
    }

    @Test
    fun cacheIsNotWrittenForGroupThatIsNotSelected() = runBlocking {
        TestStore().use { store ->
            val repo = newRepo(store)
            repo.saveSelectedGroup(groupB)

            repo.refreshSchedule(groupA)

            assertNull(repo.getCachedSchedule())
        }
    }

    @Test
    fun expiredListDoesNotReturnTheOldId() = runBlocking {
        TestStore().use { store ->
            // МАДИ список групп не отдаёт, а выбранный id новее сохранённого списка.
            store.putGroups("""[{"id":1,"name":"1бАБ1"}]""", at = 1)
            val asked = mutableListOf<Int>()
            val repo = newRepo(store, onRequest = { asked += it })
            val own = Group(9, groupA.name)
            repo.saveSelectedGroup(own)

            repo.refreshSchedule(own)

            assertEquals(own, repo.getSelectedGroup())
            assertEquals(setOf(9), asked.toSet())
        }
    }

    @Test
    fun ownGroupIsRecognisedAfterAnotherScreenRenewedItsId() = runBlocking {
        TestStore().use { store ->
            store.putGroups("""[{"id":1,"name":"2бВВ2"},{"id":9,"name":"1бАБ1"}]""")
            val asked = mutableListOf<Int>()
            val repo = newRepo(store, onRequest = { asked += it })
            repo.saveSelectedGroup(Group(9, groupA.name))

            // Экран ещё держит прежний id.
            repo.refreshSchedule(groupA)
            repo.refreshExamSchedule(groupA)

            assertEquals(setOf(9), asked.toSet())
            assertEquals(Group(9, groupA.name), repo.getCachedSchedule()?.group)
        }
    }

    @Test
    fun noDataDoesNotReplaceUpcomingExams() = runBlocking {
        for ((date, kept) in listOf(madiToday() to true, madiToday().minus(1, DateTimeUnit.DAY) to false)) {
            val ready = ExamScheduleState.Ready(listOf(Exam("Z9", date.atTime(9, 0), "1", "Z9")))
            for (known in listOf(ready, ExamScheduleState.NotYet(date))) TestStore().use { store ->
                val repo = newRepo(store)
                repo.saveSelectedGroup(groupA)
                store.put("cached_exams", Json.encodeToString(CachedExamSchedule(1, known, 123, groupA.name)))

                assertEquals(kept, runCatching { repo.refreshExamSchedule(groupA) }.isFailure)

                assertEquals(if (kept) known else ExamScheduleState.NoData, repo.getCachedExamSchedule()?.state)
            }
        }
    }

    @Test
    fun answerIsNotCachedIfGroupWasReselectedDuringRequest() = runBlocking {
        TestStore().use { store ->
            lateinit var repo: ScheduleRepository
            repo = newRepo(store, onRequest = { repo.saveSelectedGroup(groupA) })
            repo.saveSelectedGroup(groupB)

            // Запрос начат, когда выбрана другая: id этой группы никто не сверил.
            repo.refreshSchedule(groupA)
            assertEquals(groupA, repo.getSelectedGroup())
            assertNull(repo.getCachedSchedule())
        }
    }

    @Test
    fun unnamedExamCacheFollowsItsGroupToTheNewId() = runBlocking {
        TestStore().use { store ->
            val repo = newRepo(store)
            repo.saveSelectedGroup(groupA)
            store.put("cached_exams", Json.encodeToString(CachedExamSchedule(1, ExamScheduleState.NoData, 123)))
            val renewed = Group(9, groupA.name)

            repo.saveSelectedGroup(renewed)

            assertEquals(true, repo.getCachedExamSchedule()?.isOf(renewed))
        }
    }

    @Test
    fun unnamedExamCacheDoesNotPassToGroupWithTheSameId() = runBlocking {
        TestStore().use { store ->
            val repo = newRepo(store)
            repo.saveSelectedGroup(groupA)
            store.put("cached_exams", Json.encodeToString(CachedExamSchedule(1, ExamScheduleState.NoData, 123)))

            repo.saveSelectedGroup(Group(1, groupB.name))
            assertNull(repo.getCachedExamSchedule())
        }
    }
}
