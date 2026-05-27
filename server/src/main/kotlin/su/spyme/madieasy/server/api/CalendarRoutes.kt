package su.spyme.madieasy.server.api

import io.ktor.http.HttpStatusCode
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import kotlinx.serialization.Serializable
import su.spyme.madieasy.data.model.AcademicYearOption
import su.spyme.madieasy.data.model.CalendarSelection
import su.spyme.madieasy.data.model.CalendarSelectors
import su.spyme.madieasy.data.model.SpecialtyOption
import su.spyme.madieasy.data.model.StudyForm
import su.spyme.madieasy.server.service.MadiService

@Serializable
data class LevelDto(val id: Int, val name: String)

@Serializable
data class FormDto(val id: Int, val name: String)

/**
 * DTO селекторов календаря для WebApp. `StudyForm` в Kotlin — enum, и по
 * умолчанию сериализуется именем ("DAY"/"EVENING"). А WebApp ждёт числовой
 * id (1/2) — он потом отправит его обратно как `CalendarSelection.formId`.
 * Поэтому здесь раскладываем enum в пару (id, name), чтобы формат был
 * единым с остальным API.
 */
@Serializable
data class CalendarSelectorsDto(
    val years: List<AcademicYearOption>,
    val forms: List<FormDto>,
    val specialties: List<SpecialtyOption>,
    val courses: List<Int>,
)

fun CalendarSelectors.toDto() = CalendarSelectorsDto(
    years = years,
    forms = forms.map { FormDto(it.id, it.name) },
    specialties = specialties,
    courses = courses,
)

fun Route.calendarRoutes(service: MadiService) {
    route("/api/calendar") {

        get("/levels") {
            call.respond(service.getCalendarLevels().map { LevelDto(it.id, it.name) })
        }

        get("/selectors") {
            val levelId = call.request.queryParameters["levelId"]?.toIntOrNull()
                ?: throw IllegalArgumentException("обязательный параметр 'levelId' не передан")
            call.respond(service.getCalendarSelectors(levelId).toDto())
        }

        post {
            val selection = call.receive<CalendarSelection>()
            val calendar = service.getCalendar(selection)
            // Если у МАДИ нет данных для выбранной комбинации, MadiService
            // возвращает пустую заглушку. Отвечаем 404, чтобы WebApp не
            // кэшировал пустой «настроенный» календарь.
            if (calendar == null || (calendar.semesters.isEmpty() && calendar.meta.standard.isEmpty())) {
                return@post call.respond(HttpStatusCode.NotFound)
            }
            call.respond(calendar)
        }
    }
}
