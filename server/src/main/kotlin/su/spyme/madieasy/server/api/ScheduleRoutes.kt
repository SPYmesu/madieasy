package su.spyme.madieasy.server.api

import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.route
import kotlinx.datetime.Clock
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.TimeZone
import kotlinx.datetime.isoDayNumber
import kotlinx.datetime.minus
import kotlinx.datetime.toLocalDateTime
import io.ktor.http.encodeURLParameter
import su.spyme.madieasy.data.export.IcsExporter
import su.spyme.madieasy.server.service.MadiService

// Учебная неделя у МАДИ московская, а контейнер живёт в UTC: по местному
// времени сервера ночь с воскресенья на понедельник ещё принадлежит
// прошлой неделе, и выгрузка уезжала на семь дней назад.
private val MOSCOW_TZ = TimeZone.of("Europe/Moscow")

fun Route.scheduleRoutes(service: MadiService) {
    route("/api") {

        get("/groups") {
            call.respond(service.getGroups())
        }

        get("/week-type") {
            call.respond(mapOf("type" to service.getWeekType().name))
        }

        get("/week-calendar") {
            call.respond(service.getWeekCalendar())
        }

        route("/groups/{id}") {
            get("/schedule") {
                val id = call.parameters["id"]?.toIntOrNull()
                    ?: throw IllegalArgumentException("id группы должен быть числом")
                call.respond(service.getSchedule(id))
            }

            get("/exams") {
                val id = call.parameters["id"]?.toIntOrNull()
                    ?: throw IllegalArgumentException("id группы должен быть числом")
                call.respond(service.getExamSchedule(id))
            }

            get("/schedule.ics") {
                val id = call.parameters["id"]?.toIntOrNull()
                    ?: throw IllegalArgumentException("id группы должен быть числом")
                val groupName = call.request.queryParameters["name"] ?: id.toString()

                val schedule = service.getSchedule(id)
                val today = Clock.System.now().toLocalDateTime(MOSCOW_TZ).date
                val monday = today.minus(today.dayOfWeek.isoDayNumber - 1, DateTimeUnit.DAY)
                val ics = IcsExporter.export(schedule, monday, groupName)

                // Имя группы кириллическое и приходит из запроса: в кавычках
                // оставляем ASCII-запаску, настоящее имя отдаём отдельным
                // filename* по RFC 5987. Заодно чистим всё, чем можно
                // подмешать в заголовок свои строки.
                val safeName = groupName
                    .filter { it.isLetterOrDigit() || it in " -_." }
                    .trim()
                    .take(64)
                    .ifEmpty { id.toString() }
                call.response.header(
                    HttpHeaders.ContentDisposition,
                    "attachment; filename=\"$id.ics\"; " +
                        "filename*=UTF-8''${safeName.encodeURLParameter()}.ics"
                )
                call.respondText(ics, ContentType.parse("text/calendar; charset=utf-8"))
            }
        }
    }
}
