package su.spyme.madieasy.server.notifications

import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.request.httpMethod
import io.ktor.server.request.path
import io.ktor.server.request.uri
import io.ktor.server.request.receive
import io.ktor.server.request.receiveText
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.RoutingCall
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.method
import io.ktor.server.routing.patch
import io.ktor.server.routing.put
import io.ktor.server.routing.route
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.datetime.Clock
import org.slf4j.LoggerFactory

private const val PATH = "/api/notifications/me"

/** Заголовок с `Telegram.WebApp.initData`: по нему сервер узнаёт, чьи это настройки. */
const val INIT_DATA_HEADER = "X-Telegram-Init-Data"
const val MAX_INIT_DATA_HEADER = "X-Max-Init-Data"

private val log = LoggerFactory.getLogger("NotificationRoutes")

/**
 * Настройки уведомлений бота. Хранит и проверяет их только экземпляр с
 * ботом ([store] и [botToken] заданы). Реплики пересылают запрос
 * на [upstream] как есть, вместе с initData: токен бота им не нужен.
 *
 *  - `GET`    — текущие настройки, 404 если не включены;
 *  - `PUT`    — полное состояние ([NotificationState]); оба выключателя
 *               выключены — строка удаляется;
 *  - `PATCH`  — только группа и график ([NotificationTarget]), если уведомления включены;
 *  - `DELETE` — выключить всё.
 */
fun Route.notificationRoutes(store: NotificationStore?, botToken: String?, upstream: String?, client: HttpClient) {
    route(PATH) {
        if (store != null && botToken != null) {
            get {
                val user = call.verifiedUser(botToken) ?: return@get
                val state = io { store.get(user) } ?: return@get call.respond(HttpStatusCode.NotFound)
                call.respond(state)
            }
            put {
                val user = call.verifiedUser(botToken) ?: return@put
                val state = call.receive<NotificationState>().let {
                    // Те же пределы, что в мобилке: до 4 часов перед первой
                    // парой и до 90 минут перед парой после окна.
                    it.copy(settings = it.settings.copy(
                        firstLessonMinutes = it.settings.firstLessonMinutes.coerceIn(1, 240),
                        afterGapMinutes = it.settings.afterGapMinutes.coerceIn(1, 90),
                    ))
                }
                if (state.settings.firstLessonEnabled || state.settings.afterGapEnabled) io { store.put(user, state) }
                else io { store.delete(user) }
                call.respond(HttpStatusCode.NoContent)
            }
            patch {
                val user = call.verifiedUser(botToken) ?: return@patch
                val target = call.receive<NotificationTarget>()
                io { store.updateTarget(user, target) }
                call.respond(HttpStatusCode.NoContent)
            }
            delete {
                val user = call.verifiedUser(botToken) ?: return@delete
                io { store.delete(user) }
                call.respond(HttpStatusCode.NoContent)
            }
        } else if (upstream != null) {
            for (m in listOf(HttpMethod.Get, HttpMethod.Put, HttpMethod.Patch, HttpMethod.Delete)) {
                method(m) { handle { call.forwardSigned(upstream, client) } }
            }
        }
    }
}

/** Пользователь соцсети из подписанного заголовка [header]; `null` – ответ 401 уже отправлен. */
internal suspend fun RoutingCall.verifiedUser(botToken: String, header: String = INIT_DATA_HEADER): Long? {
    val user = request.headers[header]?.let { InitData.verify(it, botToken, Clock.System.now()) }
    if (user == null) respond(HttpStatusCode.Unauthorized)
    return user
}

/** Пересылает запрос с подписью на экземпляр с ботом как есть. */
internal suspend fun RoutingCall.forwardSigned(upstream: String, client: HttpClient) {
    val method = request.httpMethod
    val body = if (method != HttpMethod.Get && method != HttpMethod.Delete) receiveText() else null
    val response = runCatching {
        client.request(upstream + request.uri) {
            this.method = method
            for (name in listOf(INIT_DATA_HEADER, MAX_INIT_DATA_HEADER)) request.headers[name]?.let { header(name, it) }
            if (body != null) {
                contentType(ContentType.Application.Json)
                setBody(body)
            }
        }
    }.getOrElse {
        log.warn("${request.path()}: upstream не ответил: ${it.message}")
        return respond(HttpStatusCode.BadGateway)
    }
    respondText(response.bodyAsText(), ContentType.Application.Json, response.status)
}

private suspend fun <T> io(block: () -> T): T = withContext(Dispatchers.IO) { block() }
