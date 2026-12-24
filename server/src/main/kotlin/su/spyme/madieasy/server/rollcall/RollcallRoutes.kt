package su.spyme.madieasy.server.rollcall

import io.ktor.client.HttpClient
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.RoutingCall
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.method
import io.ktor.server.routing.patch
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import kotlinx.datetime.Instant
import kotlinx.serialization.Serializable
import su.spyme.madieasy.server.bot.GroupSchedules
import su.spyme.madieasy.server.notifications.forwardSigned
import su.spyme.madieasy.server.notifications.verifiedUser

@Serializable
data class ChatDto(val id: Long, val title: String, val settings: ChatSettings, val defaultButtons: Map<Answer, String>)

/** Только изменённые поля, у [buttons] – только изменённые кнопки; группа – именем, как его ввели. */
@Serializable
data class SettingsPatch(
    val group: String? = null,
    val threadId: Long? = null,
    val timer: Int? = null,
    val message: String? = null,
    val buttons: Map<Answer, String>? = null,
    val birthdays: Boolean? = null,
    val morning: Boolean? = null,
)

/** [birthdate] – «дд.мм.гггг», пустая строка убирает дату. */
@Serializable
data class StudentPatch(val name: String? = null, val birthdate: String? = null, val position: Int? = null)

@Serializable
data class EntryDto(val name: String, val answer: Answer?)

@Serializable
data class RollcallDto(
    val id: Long,
    val startedAt: Instant,
    val finishedAt: Instant?,
    val lesson: LessonRef?,
    val here: Int,
    val total: Int,
    val entries: List<EntryDto>? = null,
)

@Serializable
data class ErrorDto(val code: String)

private fun Rollcall.dto(here: Int, total: Int, entries: List<EntryDto>? = null) =
    RollcallDto(id, startedAt, finishedAt, lesson, here, total, entries)

/** Переклички одной соцсети: заголовок с подписью её мини-приложения, токен для проверки и кто обслуживает. */
class RollcallBackend(val header: String, val token: String, val service: RollcallService)

private data class Managed(val user: Long, val chat: Chat, val service: RollcallService)

/**
 * Перекличка в webapp. Из какой соцсети запрос, видно по заголовку, кто спрашивает – из её подписи ([verifiedUser]), управляет ли он беседой –
 * проверяется на каждый запрос: скрытый пункт меню – удобство, а не защита. Реплики без бота
 * пересылают запрос на [upstream] вместе с подписью.
 *
 *  - `GET   /chats` – беседы человека; пусто – раздела для него нет;
 *  - `PATCH /chats/{chat}` – настройки;
 *  - `GET   /chats/{chat}/students`, `PATCH` и `DELETE /chats/{chat}/students/{user}`;
 *  - `GET   /chats/{chat}/rollcalls` – история, `POST` – провести по паре;
 *  - `GET   /chats/{chat}/rollcalls/{id}` – кто был, `POST …/finish` – завершить.
 */
fun Route.rollcallRoutes(backends: List<RollcallBackend>, days: GroupSchedules, upstream: String?, client: HttpClient) {
    if (backends.isEmpty()) {
        if (upstream != null) route("/api/rollcall/{...}") {
            for (m in listOf(HttpMethod.Get, HttpMethod.Post, HttpMethod.Patch, HttpMethod.Delete)) {
                method(m) { handle { call.forwardSigned(upstream, client) } }
            }
        }
        return
    }

    suspend fun RoutingCall.signedUser(): Pair<Long, RollcallService>? {
        val backend = backends.firstOrNull { request.headers[it.header] != null }
        if (backend == null) {
            respond(HttpStatusCode.Unauthorized)
            return null
        }
        return verifiedUser(backend.token, backend.header)?.let { it to backend.service }
    }

    suspend fun RoutingCall.managed(): Managed? {
        val (user, service) = signedUser() ?: return null
        val chat = try {
            parameters["chat"]?.toLongOrNull()?.let { service.managedChat(user, it) }
        } catch (e: RollcallError) {
            respond(HttpStatusCode.ServiceUnavailable, ErrorDto(e.code))
            return null
        }
        if (chat == null) respond(HttpStatusCode.Forbidden)
        return chat?.let { Managed(user, it, service) }
    }

    /** Перекличка этой беседы: id чужой беседы даёт 404. */
    suspend fun RoutingCall.rollcallOf(chat: Chat, service: RollcallService): Rollcall? {
        val r = parameters["id"]?.toLongOrNull()?.let { service.io { rollcall(it) } }?.takeIf { it.chatId == chat.id }
        if (r == null) respond(HttpStatusCode.NotFound)
        return r
    }

    suspend fun RoutingCall.refuse(code: String) = respond(HttpStatusCode.UnprocessableEntity, ErrorDto(code))

    fun Chat.dto() = ChatDto(id, title, settings, Answer.entries.associateWith { it.button })

    route("/api/rollcall/chats") {
        get {
            val (user, service) = call.signedUser() ?: return@get
            // Пустой список значил бы «раздела нет», а соцсеть просто не ответила.
            val chats = try {
                service.chatsOf(user)
            } catch (e: RollcallError) {
                return@get call.respond(HttpStatusCode.ServiceUnavailable, ErrorDto(e.code))
            }
            call.respond(chats.map { it.dto() })
        }
        route("/{chat}") {
            patch {
                val (_, chat, service) = call.managed() ?: return@patch
                val p = call.receive<SettingsPatch>()
                if (p.timer != null && p.timer != 0 && p.timer !in ChatSettings.TIMER_RANGE) return@patch call.refuse("bad_timer")
                if (p.message != null && (p.message.isBlank() || p.message.length > 1000)) return@patch call.refuse("bad_text")
                if (p.buttons?.values?.any { it.length > 60 } == true) return@patch call.refuse("bad_text")
                val group = p.group?.let { name ->
                    val found = runCatching { days.find(name.take(50)) }.getOrNull() ?: return@patch call.refuse("groups_unavailable")
                    if (name.isBlank()) return@patch call.refuse("bad_group")
                    found.singleOrNull() ?: return@patch call.refuse("bad_group")
                }
                if (p.morning == true && group == null && chat.settings.group == null) return@patch call.refuse("no_group")
                service.io {
                    updateSettings(chat.id) { s ->
                        s.copy(
                            group = group ?: s.group,
                            threadId = p.threadId?.takeIf { it == 0L || it in s.topics } ?: s.threadId,
                            timer = p.timer ?: s.timer,
                            message = p.message?.trim() ?: s.message,
                            buttons = (s.buttons + p.buttons.orEmpty()).mapValues { it.value.trim() }.filterValues { it.isNotEmpty() },
                            birthdays = p.birthdays ?: s.birthdays,
                            morning = p.morning ?: s.morning,
                        )
                    }
                }
                val fresh = service.io { chat(chat.id) } ?: return@patch call.respond(HttpStatusCode.NotFound)
                call.respond(fresh.dto())
            }
            route("/students") {
                get {
                    val (_, chat, service) = call.managed() ?: return@get
                    call.respond(service.io { students(chat.id) })
                }
                patch("/{user}") {
                    val (_, chat, service) = call.managed() ?: return@patch
                    val id = call.parameters["user"]?.toLongOrNull()
                    val student = service.io { students(chat.id) }.firstOrNull { it.userId == id }
                        ?: return@patch call.respond(HttpStatusCode.NotFound)
                    val p = call.receive<StudentPatch>()
                    val name = if (p.name == null) student.name else validName(p.name) ?: return@patch call.refuse("bad_name")
                    val birthdate = when {
                        p.birthdate == null -> student.birthdate
                        p.birthdate.isBlank() -> null
                        else -> parseBirthdate(p.birthdate, service.today()) ?: return@patch call.refuse("bad_birthdate")
                    }
                    if (!service.io { updateStudent(chat.id, student.copy(name = name, birthdate = birthdate)) }) return@patch call.respond(HttpStatusCode.NotFound)
                    if (p.position != null) service.io { moveStudent(chat.id, student.userId, p.position) }
                    call.respond(service.io { students(chat.id) })
                }
                delete("/{user}") {
                    val (_, chat, service) = call.managed() ?: return@delete
                    call.parameters["user"]?.toLongOrNull()?.let { service.io { deleteStudent(chat.id, it) } }
                    call.respond(service.io { students(chat.id) })
                }
            }
            route("/rollcalls") {
                get {
                    val (_, chat, service) = call.managed() ?: return@get
                    call.respond(service.io { history(chat.id) }.map { it.rollcall.dto(it.here, it.total) })
                }
                post {
                    val (user, chat, service) = call.managed() ?: return@post
                    val lesson = call.receive<LessonRef>()
                    if (lesson.subject.isBlank() || lesson.subject.length > 300 || lesson.time.length > 30) return@post call.refuse("bad_lesson")
                    val r = try {
                        service.start(chat, chat.settings.threadId ?: 0, user, null, lesson)
                    } catch (e: RollcallError) {
                        return@post call.refuse(e.code)
                    }
                    call.respond(r.dto(0, service.io { entries(r.id) }.size))
                }
                get("/{id}") {
                    val (_, chat, service) = call.managed() ?: return@get
                    val r = call.rollcallOf(chat, service) ?: return@get
                    val entries = service.io { entries(r.id) }
                    call.respond(r.dto(entries.count { it.answer == Answer.HERE }, entries.size, entries.map { EntryDto(it.name, it.answer) }))
                }
                post("/{id}/finish") {
                    val (_, chat, service) = call.managed() ?: return@post
                    val r = call.rollcallOf(chat, service) ?: return@post
                    service.finish(r)
                    call.respond(HttpStatusCode.NoContent)
                }
            }
        }
    }
}
