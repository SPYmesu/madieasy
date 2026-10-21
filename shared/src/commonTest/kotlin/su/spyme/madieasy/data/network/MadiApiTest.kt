package su.spyme.madieasy.data.network

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.respondOk
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.decodeURLQueryComponent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import kotlinx.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Запросы к МАДИ сверяются с картой эндпоинтов (docs/MADI_API.md): путь, обязательные поля
 * формы и заголовок. Ожидаемые значения взяты оттуда, а не из кода MadiApi.
 */
class MadiApiTest {

    private class Sent(val method: HttpMethod, val path: String, val contentType: String?, val xhr: String?, val fields: Map<String, String>)

    private suspend fun capture(call: suspend (MadiApi) -> String): Sent {
        var sent: Sent? = null
        val engine = MockEngine { request ->
            val fields = request.body.toByteArray().decodeToString().split('&').filter { it.isNotEmpty() }.associate { pair ->
                pair.substringBefore('=').decodeURLQueryComponent(plusIsSpace = true) to
                    pair.substringAfter('=').decodeURLQueryComponent(plusIsSpace = true)
            }
            sent = Sent(
                method = request.method,
                path = request.url.encodedPath,
                contentType = request.body.contentType?.withoutParameters()?.toString(),
                xhr = request.headers["X-Requested-With"],
                fields = fields,
            )
            respondOk("ok")
        }
        assertEquals("ok", call(MadiApi(HttpClient(engine))))
        return sent!!
    }

    private class Case(
        val name: String,
        val path: String,
        val fields: Map<String, String>,
        val call: suspend (MadiApi) -> String,
    )

    // Имена параметров из таблицы «Параметры (общие имена)» карты эндпоинтов.
    private val knownParams = setOf(
        "step_no", "task_id", "tp_year", "sem_no", "kvl_id", "fo_id", "forma", "kurs", "crs_no", "crs_sem",
        "spec_id", "spec_name", "sphead", "gp_id", "gp_name", "pr_id", "pr_name", "kf_id", "kf_name", "fk_id",
        "mode", "sort", "group_type", "kaf_presel", "tab", "cur_prep", "curspec",
    )

    private val cases = listOf(
        // task=3/7: список групп; расписание группы — tab=7, экзамены группы — tab=3.
        Case("groups", "/tplan/tasks/task3,7_fastview.php", mapOf("step_no" to "1", "task_id" to "7")) { it.getGroupsHtml() },
        Case("schedule", "/tplan/tasks/tableFiller.php", mapOf("tab" to "7", "gp_id" to "90487")) { it.getScheduleHtml(90487) },
        Case("exams", "/tplan/tasks/tableFiller.php", mapOf("tab" to "3", "gp_id" to "90487")) { it.getExamScheduleHtml(90487) },
        // task=2: график учебного процесса, пример шага 3 из карты.
        Case("calendarLevels", "/tplan/tasks/task2_uchplan.php", mapOf("step_no" to "1", "task_id" to "2")) { it.getCalendarLevelsHtml() },
        Case("calendarSelectors", "/tplan/tasks/task2_uchplan.php", mapOf("step_no" to "2", "task_id" to "2", "kvl_id" to "2")) { it.getCalendarSelectorsHtml(2) },
        Case(
            "calendar", "/tplan/tasks/tableFiller.php",
            mapOf("tab" to "2", "tp_year" to "25", "fo_id" to "1", "spec_id" to "345", "crs_no" to "2", "kvl_id" to "2"),
        ) { it.getCalendarHtml(levelId = 2, yearId = 25, formId = 1, specialtyId = 345, courseNo = 2) },
        // task=4: «то же, что task=8», tab=4.
        Case(
            "teacherExams", "/tplan/tasks/tableFiller.php",
            mapOf("tab" to "4", "tp_year" to "25", "sem_no" to "1", "pr_id" to "11", "pr_name" to "Иванов И.И."),
        ) { it.getTeacherExamScheduleHtml(prId = 11, prName = "Иванов И.И.", yearId = 25, semNo = 1) },
        // task=14: календарь типа недели.
        Case("weekCalendar", "/tplan/tasks/print_calendar.php", mapOf("task_id" to "14", "step_no" to "1")) { it.getWeekCalendarHtml() },
        // task=8: список преподавателей и расписание (шаг 3).
        Case("teacherList", "/tplan/tasks/task8_prepview.php", mapOf("step_no" to "1", "task_id" to "8")) { it.getTeacherListHtml() },
        Case(
            "teacherSchedule", "/tplan/tasks/tableFiller.php",
            mapOf("tab" to "8", "tp_year" to "25", "sem_no" to "2", "pr_id" to "11", "pr_name" to "Иванов И.И."),
        ) { it.getTeacherScheduleHtml(prId = 11, prName = "Иванов И.И.", yearId = 25, semNo = 2) },
        // task=1: «тот же мастер, что task=2», эндпоинт task1_rabplan.php, tab=1 + crs_sem.
        Case("curriculumLevels", "/tplan/tasks/task1_rabplan.php", mapOf("step_no" to "1", "task_id" to "1")) { it.getCurriculumLevelsHtml() },
        Case("curriculumSelectors", "/tplan/tasks/task1_rabplan.php", mapOf("step_no" to "2", "task_id" to "1", "kvl_id" to "2")) { it.getCurriculumSelectorsHtml(2) },
        Case(
            "curriculum", "/tplan/tasks/tableFiller.php",
            mapOf(
                "tab" to "1", "tp_year" to "25", "fo_id" to "1", "spec_id" to "345",
                "crs_no" to "2", "crs_sem" to "2 Курс", "kvl_id" to "2",
            ),
        ) { it.getCurriculumHtml(levelId = 2, yearId = 25, formId = 1, specialtyId = 345, crsNo = 2, crsSem = "2 Курс") },
    )

    @Test
    fun everyMethodSendsWhatTheSpecDescribes() = runTest {
        for (case in cases) {
            val sent = capture(case.call)
            assertEquals(HttpMethod.Post, sent.method, case.name)
            assertEquals(case.path, sent.path, case.name)
            assertEquals("application/x-www-form-urlencoded", sent.contentType, case.name)
            assertEquals("XMLHttpRequest", sent.xhr, case.name)
            for ((name, value) in case.fields) assertEquals(value, sent.fields[name], "${case.name}: $name")
            assertTrue(sent.fields.keys.all { it in knownParams }, "${case.name}: поле вне карты параметров: ${sent.fields.keys}")
        }
    }

    @Test
    fun weekTypeIsPostToCalendarPhp() = runTest {
        val sent = capture { it.getWeekType() }
        assertEquals(HttpMethod.Post, sent.method)
        assertEquals("/tplan/calendar.php", sent.path)
    }

    private fun api(handler: suspend io.ktor.client.engine.mock.MockRequestHandleScope.(io.ktor.client.request.HttpRequestData) -> io.ktor.client.request.HttpResponseData) =
        MadiApi(HttpClient(MockEngine(handler)))

    @Test
    fun nonSuccessStatusBecomesApiExceptionWithStatus() = runTest {
        val e = assertFailsWith<MadiApiException> { api { respond("", HttpStatusCode.NotFound) }.getGroupsHtml() }
        assertEquals(404, e.statusCode)
        assertTrue(e !is MadiNetworkException, "404 — нет данных, а не сбой сайта")
    }

    @Test
    fun forbiddenAndServerErrorsMeanMadiIsDown() = runTest {
        for (status in listOf(HttpStatusCode.Forbidden, HttpStatusCode.InternalServerError, HttpStatusCode.BadGateway)) {
            assertFailsWith<MadiNetworkException>(status.toString()) {
                api { respond("", status) }.getGroupsHtml()
            }
        }
    }

    @Test
    fun successStatusesReturnBody() = runTest {
        assertEquals("<tr/>", api { respond("<tr/>", HttpStatusCode.Created) }.getGroupsHtml())
    }

    @Test
    fun ioFailureBecomesNetworkException() = runTest {
        val cause = IOException("нет сети")
        val e = assertFailsWith<MadiNetworkException> { api { throw cause }.getScheduleHtml(1) }
        assertEquals(MADI_NETWORK_ERROR_TOKEN, e.message)
        assertEquals(null, e.statusCode)
        assertIs<IOException>(e.cause)
    }

    @Test
    fun cancellationPropagatesUnchanged() = runTest {
        assertFailsWith<CancellationException> { api { throw CancellationException("отмена") }.getScheduleHtml(1) }
    }
}
