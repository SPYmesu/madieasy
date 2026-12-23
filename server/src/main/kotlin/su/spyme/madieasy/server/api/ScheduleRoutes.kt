package su.spyme.madieasy.server.api

import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.route
import kotlinx.datetime.Clock
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import io.ktor.http.encodeURLParameter
import su.spyme.madieasy.data.export.IcsExporter
import su.spyme.madieasy.data.model.CalendarSelection
import su.spyme.madieasy.data.model.ExamScheduleState
import su.spyme.madieasy.data.model.Group
import su.spyme.madieasy.data.model.WeekSchedule
import su.spyme.madieasy.data.model.WeekType
import su.spyme.madieasy.data.network.MadiApiException
import su.spyme.madieasy.server.service.MadiService
import su.spyme.madieasy.server.service.RoomIndex
import su.spyme.madieasy.server.service.ScheduleSnapshot

// Учебная неделя у МАДИ московская, а контейнер живёт в UTC: по местному
// времени сервера ночь с воскресенья на понедельник ещё принадлежит
// прошлой неделе, и выгрузка уезжала на семь дней назад.
private val MOSCOW_TZ = TimeZone.of("Europe/Moscow")

/**
 * МАДИ не ответил, а в кэше этого экземпляра записи нет (группу здесь ещё не
 * открывали, экземпляр только что перезапущен) — берём данные из ночного обхода
 * [RoomIndex]: он лежит на диске и есть на каждом экземпляре. Только очные группы.
 */
private suspend fun <T> orSnapshot(load: suspend () -> T, fromSnapshot: suspend (ScheduleSnapshot) -> T?, rooms: RoomIndex): T =
    try {
        load()
    } catch (e: MadiApiException) {
        rooms.snapshot?.let { fromSnapshot(it) } ?: throw e
    }

/**
 * Расписание группы из снимка: по имени, а без него по [id], если его с тех пор не отдали группе с
 * другим именем. null – нет.
 */
internal suspend fun ScheduleSnapshot.scheduleOf(id: Int, name: String?, service: MadiService): WeekSchedule? {
    if (!name.isNullOrBlank() && !name.startsWith("#")) return groups.entries.firstOrNull { it.key.name == name }?.value
    val (group, schedule) = groups.entries.firstOrNull { it.key.id == id } ?: return null
    val current = try { service.getGroups().firstOrNull { it.id == id } } catch (_: MadiApiException) { null }
    return schedule.takeIf { current == null || current.name == group.name }
}

private fun ApplicationCall.groupId(): Int =
    parameters["id"]?.toIntOrNull() ?: throw IllegalArgumentException("id группы должен быть числом")

/** Имя группы, которой клиент считает этот id; у прежних версий его нет. */
private fun ApplicationCall.groupName(): String? = request.queryParameters["name"]?.take(64)

fun Route.scheduleRoutes(service: MadiService, rooms: RoomIndex) {
    suspend fun scheduleOf(id: Int, name: String?, known: Group? = null) = orSnapshot(
        { (known ?: service.currentGroup(id, name))?.let { service.getSchedule(it) } ?: WeekSchedule(days = emptyList()) },
        { it.scheduleOf(id, known?.name?.ifEmpty { null } ?: name, service) },
        rooms,
    )

    route("/api") {

        get("/groups") {
            call.respond(orSnapshot({ service.getGroups() }, { s -> s.groups.keys.toList().ifEmpty { null } }, rooms))
        }

        get("/week-type") {
            call.respond(mapOf("type" to service.getWeekType().name))
        }

        get("/week-calendar") {
            call.respond(service.getWeekCalendar())
        }

        route("/groups/{id}") {
            get("/schedule") {
                call.respond(scheduleOf(call.groupId(), call.groupName()))
            }

            get("/exams") {
                val group = service.currentGroup(call.groupId(), call.groupName())
                call.respond<ExamScheduleState>(group?.let { service.getExamSchedule(it) } ?: ExamScheduleState.NoData)
            }

            get("/schedule.ics") {
                // Имя — из списка групп: от него зависят UID событий, и разное написание
                // в ссылке плодило бы дубли при повторном импорте. Параметр — запасной.
                val current = try { service.currentGroup(call.groupId(), call.groupName()) } catch (_: MadiApiException) { null }
                val id = current?.id ?: call.groupId()
                val groupName = current?.name?.ifEmpty { null } ?: call.groupName() ?: id.toString()

                val schedule = scheduleOf(call.groupId(), call.groupName(), current)
                // Учебный график у каждого свой — webapp передаёт выбор из своих
                // настроек. Без него выгрузка идёт до конца полугодия без праздников.
                val q = call.request.queryParameters
                val selection = runCatching {
                    CalendarSelection(
                        levelId = q["levelId"]!!.toInt(),
                        yearId = q["yearId"]!!.toInt(),
                        formId = q["formId"]!!.toInt(),
                        specialtyId = q["specialtyId"]!!.toInt(),
                        courseNo = q["courseNo"]!!.toInt(),
                    )
                }.getOrNull()
                val calendar = selection?.let { runCatching { service.getCalendar(it) }.getOrNull() }
                val now = Clock.System.now()
                val ics = IcsExporter.export(
                    schedule = schedule,
                    groupName = groupName,
                    today = now.toLocalDateTime(MOSCOW_TZ).date,
                    currentWeekType = runCatching { service.getWeekType() }.getOrDefault(WeekType.UNKNOWN),
                    weekCalendar = runCatching { service.getWeekCalendar() }.getOrDefault(emptyList()),
                    calendar = calendar,
                    stamp = now,
                )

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
