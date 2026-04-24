package su.spyme.madieasy.di

import io.ktor.client.plugins.contentnegotiation.*
import io.ktor.serialization.kotlinx.json.*
import kotlinx.serialization.json.Json
import su.spyme.madieasy.createDataStore
import su.spyme.madieasy.createHttpClient
import su.spyme.madieasy.data.network.MadiApi
import su.spyme.madieasy.data.repository.CalendarRepository
import su.spyme.madieasy.data.repository.CurriculumRepository
import su.spyme.madieasy.data.repository.FavoriteTeacherRepository
import su.spyme.madieasy.data.repository.NoteRepository
import su.spyme.madieasy.data.repository.PinRepository
import su.spyme.madieasy.data.repository.ScheduleRepository
import su.spyme.madieasy.data.repository.SettingsRepository
import su.spyme.madieasy.data.repository.TeacherRepository

object AppDependencies {
    private val dataStore by lazy { createDataStore() }

    private val httpClient by lazy {
        createHttpClient {
            install(ContentNegotiation) {
                json(Json { ignoreUnknownKeys = true })
            }
        }
    }

    val madiApi by lazy { MadiApi(httpClient) }

    val scheduleRepository by lazy { ScheduleRepository(madiApi, dataStore) }

    val settingsRepository by lazy { SettingsRepository(dataStore) }

    val calendarRepository by lazy { CalendarRepository(madiApi, dataStore) }

    val curriculumRepository by lazy { CurriculumRepository(madiApi, dataStore) }

    val pinRepository by lazy { PinRepository(dataStore) }

    val noteRepository by lazy { NoteRepository(dataStore) }

    val teacherRepository by lazy { TeacherRepository(madiApi) }

    val favoriteTeacherRepository by lazy { FavoriteTeacherRepository(dataStore) }
}
