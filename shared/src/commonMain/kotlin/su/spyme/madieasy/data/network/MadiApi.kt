package su.spyme.madieasy.data.network

import io.ktor.client.*
import io.ktor.client.request.*
import io.ktor.client.request.forms.*
import io.ktor.client.statement.*
import io.ktor.http.*
import kotlinx.coroutines.CancellationException

const val MADI_NETWORK_ERROR_TOKEN = "@@madi_network_unavailable@@"

open class MadiApiException(
    message: String,
    val statusCode: Int? = null,
    cause: Throwable? = null
) : Exception(message, cause)

class MadiNetworkException(cause: Throwable) :
    MadiApiException(MADI_NETWORK_ERROR_TOKEN, null, cause)

class MadiApi(private val client: HttpClient) {

    companion object {
        private const val BASE_URL = "https://raspisanie.madi.ru/tplan"
    }

    private suspend fun HttpResponse.requireOk(): String {
        val body = bodyAsText()
        if (status.value !in 200..299) {
            val error = MadiApiException("HTTP ${status.value}: ${status.description}", status.value)
            // 403 («Account disabled by server administrator» на всём сайте) и 5xx — сайт
            // лежит, а не «нет данных»: клиенты уходят на резерв, сервер — на кэш.
            if (status.value == 403 || status.value >= 500) throw MadiNetworkException(error)
            throw error
        }
        return body
    }

    private suspend fun <T> runRequest(block: suspend () -> T): T = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: MadiApiException) {
        throw e
    } catch (e: Throwable) {
        throw MadiNetworkException(e)
    }

    suspend fun getWeekType(): String = runRequest {
        val response = client.post("$BASE_URL/calendar.php") {
            header("X-Requested-With", "XMLHttpRequest")
        }
        response.requireOk()
    }

    private suspend fun form(path: String, vararg params: Pair<String, Any>): String = runRequest {
        val response = client.submitForm(
            url = "$BASE_URL/tasks/$path",
            formParameters = parameters {
                params.forEach { (name, value) -> append(name, value.toString()) }
            }
        ) {
            header("X-Requested-With", "XMLHttpRequest")
        }
        response.requireOk()
    }

    suspend fun getGroupsHtml(): String =
        form("task3,7_fastview.php", "step_no" to 1, "task_id" to 7)

    suspend fun getScheduleHtml(groupId: Int): String =
        form("tableFiller.php", "tab" to 7, "gp_id" to groupId)

    suspend fun getExamScheduleHtml(groupId: Int): String =
        form("tableFiller.php", "tab" to 3, "gp_id" to groupId)

    // ----- task=2: календарь учебного процесса -----

    suspend fun getCalendarLevelsHtml(): String =
        form("task2_uchplan.php", "step_no" to 1, "task_id" to 2)

    suspend fun getCalendarSelectorsHtml(levelId: Int): String =
        form("task2_uchplan.php", "step_no" to 2, "task_id" to 2, "kvl_id" to levelId)

    suspend fun getCalendarHtml(
        levelId: Int,
        yearId: Int,
        formId: Int,
        specialtyId: Int,
        courseNo: Int
    ): String = form(
        "tableFiller.php",
        "tab" to 2,
        "tp_year" to yearId,
        "fo_id" to formId,
        "spec_id" to specialtyId,
        "crs_no" to courseNo,
        "kvl_id" to levelId
    )

    // ----- task=4: расписание экзаменов преподавателя -----

    suspend fun getTeacherExamScheduleHtml(
        prId: Int,
        prName: String,
        yearId: Int,
        semNo: Int
    ): String = form(
        "tableFiller.php",
        "tab" to 4,
        "tp_year" to yearId,
        "sem_no" to semNo,
        "pr_id" to prId,
        "pr_name" to prName
    )

    // ----- task=14: календарь числителя/знаменателя -----

    suspend fun getWeekCalendarHtml(): String =
        form("print_calendar.php", "task_id" to 14, "step_no" to 1)

    // ----- task=8: расписание преподавателя -----

    suspend fun getTeacherListHtml(): String =
        form("task8_prepview.php", "step_no" to 1, "task_id" to 8)

    suspend fun getTeacherScheduleHtml(
        prId: Int,
        prName: String,
        yearId: Int,
        semNo: Int
    ): String = form(
        "tableFiller.php",
        "tab" to 8,
        "tp_year" to yearId,
        "sem_no" to semNo,
        "pr_id" to prId,
        "pr_name" to prName
    )

    // ----- task=1: рабочий учебный план -----

    suspend fun getCurriculumLevelsHtml(): String =
        form("task1_rabplan.php", "step_no" to 1, "task_id" to 1)

    suspend fun getCurriculumSelectorsHtml(levelId: Int): String =
        form("task1_rabplan.php", "step_no" to 2, "task_id" to 1, "kvl_id" to levelId)

    suspend fun getCurriculumHtml(
        levelId: Int,
        yearId: Int,
        formId: Int,
        specialtyId: Int,
        crsNo: Int,
        crsSem: String
    ): String = form(
        "tableFiller.php",
        "tab" to 1,
        "tp_year" to yearId,
        "fo_id" to formId,
        "spec_id" to specialtyId,
        "crs_no" to crsNo,
        "crs_sem" to crsSem,
        "kvl_id" to levelId
    )
}
