package su.spyme.madieasy.data.network

import io.ktor.client.*
import io.ktor.client.request.*
import io.ktor.client.request.forms.*
import io.ktor.client.statement.*
import io.ktor.http.*

class MadiApiException(message: String, val statusCode: Int? = null) : Exception(message)

class MadiApi(private val client: HttpClient) {

    companion object {
        private const val BASE_URL = "https://raspisanie.madi.ru/tplan"
    }

    private suspend fun HttpResponse.requireOk(): String {
        val body = bodyAsText()
        if (status.value !in 200..299) {
            throw MadiApiException("HTTP ${status.value}: ${status.description}", status.value)
        }
        return body
    }

    suspend fun getWeekType(): String {
        val response = client.post("$BASE_URL/calendar.php") {
            header("X-Requested-With", "XMLHttpRequest")
        }
        return response.requireOk()
    }

    suspend fun getGroupsHtml(): String {
        val response = client.submitForm(
            url = "$BASE_URL/tasks/task3,7_fastview.php",
            formParameters = parameters {
                append("step_no", "1")
                append("task_id", "7")
            }
        ) {
            header("X-Requested-With", "XMLHttpRequest")
        }
        return response.requireOk()
    }

    suspend fun getScheduleHtml(groupId: Int): String {
        val response = client.submitForm(
            url = "$BASE_URL/tasks/tableFiller.php",
            formParameters = parameters {
                append("tab", "7")
                append("gp_id", groupId.toString())
            }
        ) {
            header("X-Requested-With", "XMLHttpRequest")
        }
        return response.requireOk()
    }

    suspend fun getExamScheduleHtml(groupId: Int): String {
        val response = client.submitForm(
            url = "$BASE_URL/tasks/tableFiller.php",
            formParameters = parameters {
                append("tab", "3")
                append("gp_id", groupId.toString())
            }
        ) {
            header("X-Requested-With", "XMLHttpRequest")
        }
        return response.requireOk()
    }

    // ----- task=2: Academic process schedule -----

    suspend fun getCalendarLevelsHtml(): String {
        val response = client.submitForm(
            url = "$BASE_URL/tasks/task2_uchplan.php",
            formParameters = parameters {
                append("step_no", "1")
                append("task_id", "2")
            }
        ) {
            header("X-Requested-With", "XMLHttpRequest")
        }
        return response.requireOk()
    }

    suspend fun getCalendarSelectorsHtml(levelId: Int): String {
        val response = client.submitForm(
            url = "$BASE_URL/tasks/task2_uchplan.php",
            formParameters = parameters {
                append("step_no", "2")
                append("task_id", "2")
                append("kvl_id", levelId.toString())
            }
        ) {
            header("X-Requested-With", "XMLHttpRequest")
        }
        return response.requireOk()
    }

    suspend fun getCalendarHtml(
        levelId: Int,
        yearId: Int,
        formId: Int,
        specialtyId: Int,
        courseNo: Int
    ): String {
        val response = client.submitForm(
            url = "$BASE_URL/tasks/tableFiller.php",
            formParameters = parameters {
                append("tab", "2")
                append("tp_year", yearId.toString())
                append("fo_id", formId.toString())
                append("spec_id", specialtyId.toString())
                append("crs_no", courseNo.toString())
                append("kvl_id", levelId.toString())
            }
        ) {
            header("X-Requested-With", "XMLHttpRequest")
        }
        return response.requireOk()
    }

    // ----- task=4: Teacher exam schedule -----

    suspend fun getTeacherExamScheduleHtml(
        prId: Int,
        prName: String,
        yearId: Int,
        semNo: Int
    ): String {
        val response = client.submitForm(
            url = "$BASE_URL/tasks/tableFiller.php",
            formParameters = parameters {
                append("tab", "4")
                append("tp_year", yearId.toString())
                append("sem_no", semNo.toString())
                append("pr_id", prId.toString())
                append("pr_name", prName)
            }
        ) {
            header("X-Requested-With", "XMLHttpRequest")
        }
        return response.requireOk()
    }

    // ----- task=14: Week type calendar -----

    suspend fun getWeekCalendarHtml(): String {
        val response = client.submitForm(
            url = "$BASE_URL/tasks/print_calendar.php",
            formParameters = parameters {
                append("task_id", "14")
                append("step_no", "1")
            }
        ) {
            header("X-Requested-With", "XMLHttpRequest")
        }
        return response.requireOk()
    }

    // ----- task=8: Teacher schedule -----

    suspend fun getTeacherListHtml(): String {
        val response = client.submitForm(
            url = "$BASE_URL/tasks/task8_prepview.php",
            formParameters = parameters {
                append("step_no", "1")
                append("task_id", "8")
            }
        ) {
            header("X-Requested-With", "XMLHttpRequest")
        }
        return response.requireOk()
    }

    suspend fun getTeacherScheduleHtml(
        prId: Int,
        prName: String,
        yearId: Int,
        semNo: Int
    ): String {
        val response = client.submitForm(
            url = "$BASE_URL/tasks/tableFiller.php",
            formParameters = parameters {
                append("tab", "8")
                append("tp_year", yearId.toString())
                append("sem_no", semNo.toString())
                append("pr_id", prId.toString())
                append("pr_name", prName)
            }
        ) {
            header("X-Requested-With", "XMLHttpRequest")
        }
        return response.requireOk()
    }

    // ----- task=1: Curriculum (Рабочий учебный план) -----

    suspend fun getCurriculumLevelsHtml(): String {
        val response = client.submitForm(
            url = "$BASE_URL/tasks/task1_rabplan.php",
            formParameters = parameters {
                append("step_no", "1")
                append("task_id", "1")
            }
        ) {
            header("X-Requested-With", "XMLHttpRequest")
        }
        return response.requireOk()
    }

    suspend fun getCurriculumSelectorsHtml(levelId: Int): String {
        val response = client.submitForm(
            url = "$BASE_URL/tasks/task1_rabplan.php",
            formParameters = parameters {
                append("step_no", "2")
                append("task_id", "1")
                append("kvl_id", levelId.toString())
            }
        ) {
            header("X-Requested-With", "XMLHttpRequest")
        }
        return response.requireOk()
    }

    // ----- task=17: Distance learning schedule (groups) -----

    suspend fun getZaochScheduleHtml(taskId: Int = 17): String {
        val response = client.submitForm(
            url = "$BASE_URL/tasks/zaoch.php",
            formParameters = parameters {
                append("task_id", taskId.toString())
                append("step_no", "1")
            }
        ) {
            header("X-Requested-With", "XMLHttpRequest")
        }
        return response.requireOk()
    }

    suspend fun getCurriculumHtml(
        levelId: Int,
        yearId: Int,
        formId: Int,
        specialtyId: Int,
        crsNo: Int,
        crsSem: String
    ): String {
        val response = client.submitForm(
            url = "$BASE_URL/tasks/tableFiller.php",
            formParameters = parameters {
                append("tab", "1")
                append("tp_year", yearId.toString())
                append("fo_id", formId.toString())
                append("spec_id", specialtyId.toString())
                append("crs_no", crsNo.toString())
                append("crs_sem", crsSem)
                append("kvl_id", levelId.toString())
            }
        ) {
            header("X-Requested-With", "XMLHttpRequest")
        }
        return response.requireOk()
    }
}
