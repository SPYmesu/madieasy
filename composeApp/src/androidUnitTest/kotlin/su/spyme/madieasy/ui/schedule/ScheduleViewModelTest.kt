package su.spyme.madieasy.ui.schedule

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.lifecycle.viewModelScope
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.respondError
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import su.spyme.madieasy.data.model.AcademicCalendar
import su.spyme.madieasy.data.model.CachedCalendar
import su.spyme.madieasy.data.model.CachedExamSchedule
import su.spyme.madieasy.data.model.CalendarMeta
import su.spyme.madieasy.data.model.CalendarSelection
import su.spyme.madieasy.data.model.DayEvent
import su.spyme.madieasy.data.model.Exam
import su.spyme.madieasy.data.model.ExamScheduleState
import su.spyme.madieasy.data.model.Group
import su.spyme.madieasy.data.model.LessonPin
import su.spyme.madieasy.data.model.ScheduleSubject
import su.spyme.madieasy.data.network.MadiApi
import su.spyme.madieasy.data.network.ReserveApi
import su.spyme.madieasy.data.repository.CalendarRepository
import su.spyme.madieasy.data.repository.CurriculumRepository
import su.spyme.madieasy.data.repository.NoteRepository
import su.spyme.madieasy.data.repository.PinRepository
import su.spyme.madieasy.data.repository.ScheduleRepository
import su.spyme.madieasy.data.repository.SettingsRepository
import su.spyme.madieasy.data.repository.TeacherRepository
import su.spyme.madieasy.data.repository.ZaochRepository
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

@OptIn(ExperimentalCoroutinesApi::class)
class ScheduleViewModelTest {

    /** Уже прочитанное хранилище: отвечает сразу, не уступая управления. */
    private class ReadyStore : DataStore<Preferences> {
        override val data = MutableStateFlow(emptyPreferences())
        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences =
            transform(data.value).also { data.value = it }
    }

    // Как Main.immediate на устройстве: корутина из конструктора начинается сразу.
    @BeforeTest
    fun setUp() {
        // Логгер приложения пишет в android.util.Log, которого в JVM-тесте нет.
        System.setProperty("slf4j.provider", "org.slf4j.helpers.NOP_FallbackServiceProvider")
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @AfterTest
    fun tearDown() = Dispatchers.resetMain()

    private val own = Group(1, "1бАБ1")
    // В сравнении остался прежний id группы, в свежем списке у неё уже новый.
    private val other = Group(2, "2бВВ2")

    private suspend fun readyStore(groupsAt: Long = System.currentTimeMillis()) = ReadyStore().apply {
        updateData { prefs ->
            prefs.toMutablePreferences().apply {
                this[stringPreferencesKey("cached_groups")] = """[{"id":1,"name":"1бАБ1"},{"id":5,"name":"2бВВ2"}]"""
                this[longPreferencesKey("cached_groups_at")] = groupsAt
            }
        }
    }

    private fun viewOf(other: Group, store: ReadyStore, client: HttpClient, schedules: ScheduleRepository): ScheduleViewModel {
        val api = MadiApi(client)
        return ScheduleViewModel(
            schedules, CalendarRepository(api, store), SettingsRepository(store), CurriculumRepository(api, store),
            PinRepository(store), NoteRepository(store), ZaochRepository(client, "https://z9.test"), TeacherRepository(api),
            viewed = other,
        )
    }

    // Ответы сети приходят в других потоках. isReady ставится последним: дальше модель работает только в потоке теста.
    private suspend fun ScheduleViewModel.awaitLoaded() = withTimeout(10_000) { isReady.first { it } }

    // Недогруженное не должно проснуться после resetMain.
    private suspend fun ScheduleViewModel.stop() = viewModelScope.coroutineContext.job.cancelAndJoin()

    @Test
    fun viewedGroupOpensWithReadyStorageAndKeepsTheSelection() = runBlocking {
        val store = readyStore()
        val client = HttpClient(MockEngine { respondError(HttpStatusCode.BadGateway) })
        val schedules = ScheduleRepository(MadiApi(client), store)
        schedules.saveSelectedGroup(own)

        val viewModel = viewOf(other, store, client, schedules)

        assertEquals(ScheduleSubject.FullTimeGroup(5, other.name), viewModel.selectedSubject.value)
        assertEquals(own, schedules.getSelectedGroup())
        viewModel.stop()
        client.close()
    }

    @Test
    fun recordsStayHiddenUntilTheGroupIdIsConfirmed() = runBlocking {
        val now = System.currentTimeMillis()
        val cases = listOf(
            // Список групп устарел и не обновился: id 5 из него мог уже достаться другой группе.
            Triple(1L, own, false),
            Triple(now, own, true),
            // Список свежий, но под id 5 выбрана другая группа: пин – её.
            Triple(now, Group(5, "3бГГ3"), false),
        )
        for ((groupsAt, selected, confirmed) in cases) {
            val store = readyStore(groupsAt)
            val client = HttpClient(MockEngine { respondError(HttpStatusCode.BadGateway) })
            val schedules = ScheduleRepository(MadiApi(client), store)
            schedules.saveSelectedGroup(selected)
            val pins = PinRepository(store)
            pins.pinLesson(LessonPin(100000, 1, "09:00", "Z9", "g:5"))

            val viewModel = viewOf(other, store, client, schedules)
            viewModel.awaitLoaded()

            assertEquals(confirmed, viewModel.ownerConfirmed.value)
            assertEquals(if (confirmed) 1 else 0, viewModel.lessonPins.value.size)
            viewModel.unpinLesson(100000, 1, "09:00")
            assertEquals(if (confirmed) 0 else 1, pins.pinsFlow.first().size)
            viewModel.stop()
            client.close()
        }
    }

    @Test
    fun newIdOfTheViewedGroupIsPickedUpBeforeWritingAndOnRefresh() = runBlocking {
        val store = readyStore()
        val client = HttpClient(MockEngine { respondError(HttpStatusCode.BadGateway) })
        val schedules = ScheduleRepository(MadiApi(client), store)
        schedules.saveSelectedGroup(own)
        val viewModel = viewOf(other, store, client, schedules)
        viewModel.awaitLoaded()
        withTimeout(10_000) {
            store.updateData { prefs ->
                prefs.toMutablePreferences().apply {
                    this[stringPreferencesKey("cached_groups")] = """[{"id":1,"name":"1бАБ1"},{"id":7,"name":"2бВВ2"}]"""
                }
            }
            // Обновлял список другой экран: прежний id проверяется уже при записи.
            viewModel.pinLesson(LessonPin(100000, 1, "09:00", "Z9"))
            assertEquals(emptyList(), PinRepository(store).pinsFlow.first())
            viewModel.selectedSubject.first { it == ScheduleSubject.FullTimeGroup(7, other.name) }
            viewModel.ownerConfirmed.first { it }
        }
        withTimeout(10_000) {
            store.updateData { prefs ->
                prefs.toMutablePreferences().apply { this[stringPreferencesKey("cached_groups")] = """[{"id":9,"name":"2бВВ2"}]""" }
            }
            viewModel.refresh()
            viewModel.selectedSubject.first { it == ScheduleSubject.FullTimeGroup(9, other.name) }
        }
        // Правка, открытая под прежним id, уже не пишется.
        viewModel.saveEvent(LocalDate(2026, 12, 24), "09:00", "Z9", "", DayEvent(1, "g:5", "2026-12-24", "09:00", "Z9"))
        assertEquals(emptyList(), NoteRepository(store).eventsFlow.first())
        viewModel.stop()
        client.close()
    }

    @Test
    fun confirmedOwnerSurvivesTheListGettingOld() = runBlocking {
        val store = readyStore()
        val client = HttpClient(MockEngine { respondError(HttpStatusCode.BadGateway) })
        val schedules = ScheduleRepository(MadiApi(client), store)
        schedules.saveSelectedGroup(own)
        val viewModel = viewOf(other, store, client, schedules)
        viewModel.awaitLoaded()
        store.updateData { prefs -> prefs.toMutablePreferences().apply { this[longPreferencesKey("cached_groups_at")] = 1L } }
        viewModel.pinLesson(LessonPin(100000, 1, "09:00", "Z9"))
        withTimeout(10_000) { PinRepository(store).pinsFlow.first { it.size == 1 } }
        viewModel.stop()
        client.close()
    }

    @Test
    fun recordsHideWhenTheOwnGroupGetsTheViewedId() = runBlocking {
        val store = readyStore()
        val client = HttpClient(MockEngine { respondError(HttpStatusCode.BadGateway) })
        val schedules = ScheduleRepository(MadiApi(client), store)
        schedules.saveSelectedGroup(own)
        val viewModel = viewOf(other, store, client, schedules)
        withTimeout(10_000) {
            viewModel.error.first { it != null }
            viewModel.ownerConfirmed.first { it }
            schedules.saveSelectedGroup(own.copy(id = 5))
            viewModel.ownerConfirmed.first { !it }
        }
        viewModel.stop()
        client.close()
    }

    @Test
    fun falseNoDataKeepsTheViewedUpcomingExams() = runBlocking {
        val store = readyStore()
        val madi = HttpClient(MockEngine { respondError(HttpStatusCode.BadGateway) })
        // Группу раньше выбирали: в общем кэше осталось её прежнее «нет данных».
        store.updateData { prefs ->
            prefs.toMutablePreferences().apply {
                this[stringPreferencesKey("cached_exams")] = Json.encodeToString(CachedExamSchedule(5, ExamScheduleState.NoData, 1, other.name))
            }
        }
        val known: ExamScheduleState = ExamScheduleState.Ready(listOf(Exam("Z9", LocalDateTime(2999, 1, 1, 9, 0), "", "")))
        var answer = known
        val reserveClient = HttpClient(MockEngine { request ->
            if (!request.url.encodedPath.endsWith("/exams")) respondError(HttpStatusCode.BadGateway)
            else respond(Json.encodeToString(answer), headers = headersOf(HttpHeaders.ContentType, "application/json"))
        })
        val schedules = ScheduleRepository(MadiApi(madi), store, ReserveApi(reserveClient, "https://reserve.test") { 0L })
        schedules.saveSelectedGroup(own)
        val viewModel = viewOf(other, store, madi, schedules)
        withTimeout(10_000) {
            viewModel.examState.first { it == known }
            viewModel.isLoading.first { !it }
            answer = ExamScheduleState.NoData
            viewModel.refresh()
            viewModel.staleSince.first { it != null }
            viewModel.isLoading.first { !it }
        }
        assertEquals(known, viewModel.examState.value)
        viewModel.stop()
        madi.close()
        reserveClient.close()
    }

    @Test
    fun keptExamsAreMarkedStaleWhenTheScheduleCameFromCache() = runBlocking {
        val store = readyStore()
        val madi = HttpClient(MockEngine { respondError(HttpStatusCode.BadGateway) })
        val days = """{"days":[{"dayOfWeek":"Понедельник","lessons":[],"allDay":[{"title":"Z9","frequency":"WEEKLY"}]}]}"""
        // Группу раньше выбирали: пары в общем кэше есть, экзаменов нет.
        store.updateData { prefs ->
            prefs.toMutablePreferences().apply {
                this[stringPreferencesKey("cached_schedule")] = """{"group":{"id":5,"name":"2бВВ2"},"schedule":$days,"cachedAt":1}"""
            }
        }
        val known: ExamScheduleState = ExamScheduleState.Ready(listOf(Exam("Z9", LocalDateTime(2999, 1, 1, 9, 0), "", "")))
        var examsDown = false
        val reserveClient = HttpClient(MockEngine { request ->
            val path = request.url.encodedPath
            val body = if (path.endsWith("/schedule")) days else if (path.endsWith("/exams") && !examsDown) Json.encodeToString(known) else null
            if (body == null) respondError(HttpStatusCode.BadGateway)
            else respond(body, headers = headersOf(HttpHeaders.ContentType, "application/json"))
        })
        val schedules = ScheduleRepository(MadiApi(madi), store, ReserveApi(reserveClient, "https://reserve.test") { 0L })
        schedules.saveSelectedGroup(own)
        val viewModel = viewOf(other, store, madi, schedules)
        withTimeout(10_000) {
            viewModel.examState.first { it == known }
            examsDown = true
            viewModel.refresh()
            viewModel.staleSince.first { it != null }
        }
        assertEquals(known, viewModel.examState.value)
        viewModel.stop()
        madi.close()
        reserveClient.close()
    }

    @Test
    fun ownCalendarChangesShowUpInTheOpenView() = runBlocking {
        val store = readyStore()
        val client = HttpClient(MockEngine { respondError(HttpStatusCode.BadGateway) })
        val schedules = ScheduleRepository(MadiApi(client), store)
        schedules.saveSelectedGroup(own)
        SettingsRepository(store).setAutoSetupGroup(own.name)
        val viewModel = viewOf(own, store, client, schedules)
        for (title in listOf("Z9-1", "Z9-2")) {
            val calendar = AcademicCalendar(CalendarMeta(title, "", "", "", 1, null, null), emptyList(), emptyList())
            store.updateData { prefs ->
                prefs.toMutablePreferences().apply {
                    this[stringPreferencesKey("cached_calendar")] = Json.encodeToString(CachedCalendar(CalendarSelection(1, 1, 1, 1, 1), calendar, 0))
                }
            }
            withTimeout(10_000) { viewModel.academicCalendar.first { it == calendar } }
        }
        viewModel.stop()
        client.close()
    }

    @Test
    fun failedRefreshKeepsTheViewedSchedule() = runBlocking {
        val store = readyStore()
        val madi = HttpClient(MockEngine { respondError(HttpStatusCode.BadGateway) })
        var down = false
        val reserveClient = HttpClient(MockEngine { request ->
            if (down || !request.url.encodedPath.endsWith("/schedule")) respondError(HttpStatusCode.BadGateway)
            else respond(
                """{"days":[{"dayOfWeek":"Понедельник","lessons":[],"allDay":[{"title":"Z9","frequency":"WEEKLY"}]}]}""",
                headers = headersOf(HttpHeaders.ContentType, "application/json"),
            )
        })
        val schedules = ScheduleRepository(MadiApi(madi), store, ReserveApi(reserveClient, "https://reserve.test") { 0L })
        schedules.saveSelectedGroup(own)
        val viewModel = viewOf(other, store, madi, schedules)

        withTimeout(10_000) {
            val shown = viewModel.schedule.first { it != null }
            viewModel.isLoading.first { !it }
            down = true
            viewModel.refresh()
            viewModel.staleSince.first { it != null }
            assertEquals(shown, viewModel.schedule.value)
            assertNull(viewModel.error.value)
        }
        assertNull(schedules.getCachedSchedule())
        viewModel.stop()
        madi.close()
        reserveClient.close()
    }
}
