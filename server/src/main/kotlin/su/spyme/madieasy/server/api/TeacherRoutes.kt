package su.spyme.madieasy.server.api

import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.route
import su.spyme.madieasy.data.network.MadiApiException
import su.spyme.madieasy.server.service.MadiService
import su.spyme.madieasy.server.service.RoomIndex
import su.spyme.madieasy.server.webapp.teacherIndex
import su.spyme.madieasy.server.webapp.toSchedule

fun Route.teacherRoutes(service: MadiService, rooms: RoomIndex) {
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
                val schedule = try {
                    service.getTeacherSchedule(id, name)
                } catch (e: MadiApiException) {
                    // МАДИ не ответил, в кэше записи нет — собираем из ночного снимка расписаний
                    // групп. Нет там преподавателя (однофамилец, только заочники) — прежняя ошибка.
                    val snapshot = rooms.snapshot ?: throw e
                    teacherIndex(snapshot, service.getTeachers())[id]?.toSchedule() ?: throw e
                }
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
