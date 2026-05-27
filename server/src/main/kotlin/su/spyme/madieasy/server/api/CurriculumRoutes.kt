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
import su.spyme.madieasy.data.model.CourseSemesterOption
import su.spyme.madieasy.data.model.CurriculumSelection
import su.spyme.madieasy.data.model.CurriculumSelectors
import su.spyme.madieasy.data.model.SpecialtyOption
import su.spyme.madieasy.server.service.MadiService

@Serializable
data class CurriculumSelectorsDto(
    val years: List<AcademicYearOption>,
    val forms: List<FormDto>,
    val specialties: List<SpecialtyOption>,
    val courses: List<CourseSemesterOption>,
)

fun CurriculumSelectors.toDto() = CurriculumSelectorsDto(
    years = years,
    forms = forms.map { FormDto(it.id, it.name) },
    specialties = specialties,
    courses = courses,
)

fun Route.curriculumRoutes(service: MadiService) {
    route("/api/curriculum") {

        get("/levels") {
            call.respond(service.getCurriculumLevels().map { LevelDto(it.id, it.name) })
        }

        get("/selectors") {
            val levelId = call.request.queryParameters["levelId"]?.toIntOrNull()
                ?: throw IllegalArgumentException("обязательный параметр 'levelId' не передан")
            call.respond(service.getCurriculumSelectors(levelId).toDto())
        }

        post {
            val selection = call.receive<CurriculumSelection>()
            val curriculum = service.getCurriculum(selection)
            if (curriculum == null || (curriculum.disciplines.isEmpty() && curriculum.meta.standard.isEmpty())) {
                return@post call.respond(HttpStatusCode.NotFound)
            }
            call.respond(curriculum)
        }
    }
}
