package su.spyme.madieasy.server.api

import io.ktor.http.HttpStatusCode
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.route
import su.spyme.madieasy.server.service.MadiService

fun Route.teacherRoutes(service: MadiService) {
    route("/api/teachers") {

        get {
            call.respond(service.getTeachers())
        }

        route("/{id}") {
            get("/schedule") {
                val id = call.parameters["id"]?.toIntOrNull()
                    ?: throw IllegalArgumentException("id преподавателя должен быть числом")
                val name = call.request.queryParameters["name"]
                    ?: throw IllegalArgumentException("обязательный параметр 'name' не передан")
                val schedule = service.getTeacherSchedule(id, name)
                    ?: return@get call.respond(HttpStatusCode.NotFound)
                call.respond(schedule)
            }

            get("/exams") {
                val id = call.parameters["id"]?.toIntOrNull()
                    ?: throw IllegalArgumentException("id преподавателя должен быть числом")
                val name = call.request.queryParameters["name"]
                    ?: throw IllegalArgumentException("обязательный параметр 'name' не передан")
                call.respond(service.getTeacherExams(id, name))
            }
        }
    }
}
