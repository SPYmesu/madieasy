package su.spyme.madieasy.data.network

import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.datetime.Clock
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import su.spyme.madieasy.data.model.*

/**
 * Резерв на время, когда сайт МАДИ не отвечает: те же данные с нашего сервера
 * (`/api/...`, им пользуется webapp), уже разобранные в модели.
 *
 * Первым всегда идёт МАДИ — если лежат наши серверы, приложение работает от
 * МАДИ. Не ответил МАДИ — берём с нашего сервера, и [MADI_RETRY_MS] сразу
 * идём сюда, не дожидаясь таймаута МАДИ на каждом экране.
 *
 * Исключение – расписание и экзамены группы, id которой не сверен со списком МАДИ: их берём
 * только здесь, по имени (`ScheduleRepository.loadChecked`). По такому id МАДИ отдал бы чужие пары.
 */
class ReserveApi(
    private val client: HttpClient,
    baseUrl: String,
    private val now: () -> Long = { Clock.System.now().toEpochMilliseconds() },
) {
    private val api = baseUrl.trimEnd('/') + "/api"
    private val json = Json { ignoreUnknownKeys = true }

    private val _madiDown = MutableStateFlow(false)

    /** МАДИ не ответил, данные идут с нашего сервера — экраны пишут это под спиннером. */
    val madiDown: StateFlow<Boolean> = _madiDown

    private var retryMadiAt = 0L

    /**
     * [madi] — запрос к МАДИ с разбором, [reserve] — то же с нашего сервера. На резерв
     * переходим только при сетевом сбое или 5xx у МАДИ. Резерв тоже не ответил —
     * наверх уходит ошибка МАДИ: её текст и показывает экран.
     */
    suspend fun <T> madiOr(reserve: suspend ReserveApi.() -> T, madi: suspend () -> T): T {
        if (now() < retryMadiAt) {
            try {
                return reserve()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                // Сервер не ответил — вдруг МАДИ уже поднялся.
            }
        }
        val result = try {
            madi()
        } catch (e: MadiApiException) {
            if (e !is MadiNetworkException && (e.statusCode ?: 500) < 500) throw e
            _madiDown.value = true
            retryMadiAt = now() + MADI_RETRY_MS
            return try {
                reserve()
            } catch (c: CancellationException) {
                throw c
            } catch (_: Throwable) {
                throw e
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IllegalStateException) {
            // МАДИ ответил 200, но заглушкой без нужной разметки — парсер не нашёл
            // форму. Сайт жив, поэтому за резервом идёт только этот запрос.
            return try {
                reserve()
            } catch (c: CancellationException) {
                throw c
            } catch (_: Throwable) {
                throw e
            }
        }
        _madiDown.value = false
        retryMadiAt = 0
        return result
    }

    suspend fun groups(): List<Group> = get("/groups")

    // С именем сервер находит группу, даже если её id в его списке другой.
    suspend fun schedule(groupId: Int, name: String): WeekSchedule = get("/groups/$groupId/schedule", "name" to name)
    suspend fun exams(groupId: Int, name: String): ExamScheduleState = get("/groups/$groupId/exams", "name" to name)

    suspend fun weekCalendar(): List<WeekCalendarEntry> = get("/week-calendar")
    suspend fun weekType(): WeekType = WeekType.valueOf(get<WeekTypeDto>("/week-type").type)

    suspend fun teachers(): List<Teacher> = get("/teachers")

    // Пустое расписание сервер отдаёт как `days = []`, МАДИ-парсер — как null.
    suspend fun teacherSchedule(prId: Int, prName: String): TeacherSchedule? =
        get<TeacherSchedule>("/teachers/$prId/schedule", "name" to prName).takeIf { it.days.isNotEmpty() }

    suspend fun teacherExams(prId: Int, prName: String): ExamScheduleState =
        get("/teachers/$prId/exams", "name" to prName)

    suspend fun calendarLevels(): List<EducationLevel> = levels("/calendar/levels")

    suspend fun calendarSelectors(levelId: Int): CalendarSelectors =
        get<SelectorsDto<Int>>("/calendar/selectors", "levelId" to levelId)
            .let { CalendarSelectors(it.years, it.studyForms(), it.specialties, it.courses) }

    suspend fun calendar(selection: CalendarSelection): AcademicCalendar? =
        post("/calendar", json.encodeToString(selection))

    suspend fun curriculumLevels(): List<EducationLevel> = levels("/curriculum/levels")

    suspend fun curriculumSelectors(levelId: Int): CurriculumSelectors =
        get<SelectorsDto<CourseSemesterOption>>("/curriculum/selectors", "levelId" to levelId)
            .let { CurriculumSelectors(it.years, it.studyForms(), it.specialties, it.courses) }

    suspend fun curriculum(selection: CurriculumSelection): Curriculum? =
        post("/curriculum", json.encodeToString(selection))

    private suspend fun levels(path: String): List<EducationLevel> =
        get<List<IdDto>>(path).mapNotNull { EducationLevel.fromId(it.id) }

    private suspend inline fun <reified T> get(path: String, vararg params: Pair<String, Any>): T =
        client.get(api + path) { params.forEach { (k, v) -> parameter(k, v) } }.decode()

    /** 404 — у МАДИ нет данных на такую выборку, как null у парсера. */
    private suspend inline fun <reified T : Any> post(path: String, body: String): T? {
        val response = client.post(api + path) {
            contentType(ContentType.Application.Json)
            setBody(body)
        }
        if (response.status == HttpStatusCode.NotFound) return null
        return response.decode()
    }

    private suspend inline fun <reified T> HttpResponse.decode(): T {
        check(status.isSuccess()) { "HTTP ${status.value}" }
        return json.decodeFromString(bodyAsText())
    }

    // Формат ответов сервера там, где он расходится с моделями приложения.
    @Serializable
    private class WeekTypeDto(val type: String)

    @Serializable
    private class IdDto(val id: Int)

    @Serializable
    private class SelectorsDto<C>(
        val years: List<AcademicYearOption>,
        val forms: List<IdDto>,
        val specialties: List<SpecialtyOption>,
        val courses: List<C>,
    ) {
        fun studyForms() = forms.mapNotNull { StudyForm.fromId(it.id) }
    }

    companion object {
        const val MADI_RETRY_MS = 5 * 60 * 1000L
    }
}

/** Без резерва (тесты репозиториев) — только МАДИ. */
suspend fun <T> ReserveApi?.madiOrReserve(reserve: suspend ReserveApi.() -> T, madi: suspend () -> T): T =
    if (this == null) madi() else madiOr(reserve, madi)
