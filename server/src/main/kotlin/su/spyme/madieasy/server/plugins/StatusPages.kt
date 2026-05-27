package su.spyme.madieasy.server.plugins

import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.application.install
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.response.respond
import kotlinx.serialization.Serializable
import org.slf4j.LoggerFactory
import su.spyme.madieasy.data.network.MadiApiException
import su.spyme.madieasy.data.network.MadiNetworkException

@Serializable
private data class ErrorPayload(val error: String, val code: String? = null)

private val log = LoggerFactory.getLogger("StatusPages")

fun Application.configureStatusPages() {
    install(StatusPages) {
        exception<MadiNetworkException> { call, cause ->
            log.warn("Сайт МАДИ недоступен: {}", cause.message)
            call.respond(
                HttpStatusCode.BadGateway,
                ErrorPayload("Сайт МАДИ сейчас недоступен", "madi_unavailable")
            )
        }
        exception<MadiApiException> { call, cause ->
            val code = cause.statusCode
            val status = when {
                code != null && code in 400..499 -> HttpStatusCode.fromValue(code)
                else -> HttpStatusCode.BadGateway
            }
            log.warn("Ошибка ответа МАДИ: {}", cause.message)
            call.respond(status, ErrorPayload(cause.message ?: "Ошибка API МАДИ", "madi_api_error"))
        }
        exception<IllegalArgumentException> { call, cause ->
            call.respond(
                HttpStatusCode.BadRequest,
                ErrorPayload(cause.message ?: "Неверный запрос", "bad_request")
            )
        }
        exception<Throwable> { call, cause ->
            log.error("Необработанная ошибка", cause)
            call.respond(
                HttpStatusCode.InternalServerError,
                ErrorPayload("Внутренняя ошибка сервера", "internal_error")
            )
        }
    }
}
