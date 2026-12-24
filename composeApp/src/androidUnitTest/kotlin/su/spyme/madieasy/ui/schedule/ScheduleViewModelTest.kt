package su.spyme.madieasy.ui.schedule

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.lifecycle.viewModelScope
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respondError
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import su.spyme.madieasy.data.model.Group
import su.spyme.madieasy.data.model.ScheduleSubject
import su.spyme.madieasy.data.network.MadiApi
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

    @Test
    fun viewedGroupOpensWithReadyStorageAndKeepsTheSelection() = runBlocking {
        val store = ReadyStore()
        val client = HttpClient(MockEngine { respondError(HttpStatusCode.BadGateway) })
        val api = MadiApi(client)
        val schedules = ScheduleRepository(api, store)
        val own = Group(1, "1бАБ1")
        val other = Group(2, "2бВВ2")
        schedules.saveSelectedGroup(own)

        val viewModel = ScheduleViewModel(
            schedules, CalendarRepository(api, store), SettingsRepository(store), CurriculumRepository(api, store),
            PinRepository(store), NoteRepository(store), ZaochRepository(client, "https://z9.test"), TeacherRepository(api),
            viewed = other,
        )

        assertEquals(ScheduleSubject.FullTimeGroup(other.id, other.name), viewModel.selectedSubject.value)
        assertEquals(own, schedules.getSelectedGroup())

        // Недогруженное не должно проснуться после resetMain.
        viewModel.viewModelScope.coroutineContext.job.cancelAndJoin()
        client.close()
    }
}
