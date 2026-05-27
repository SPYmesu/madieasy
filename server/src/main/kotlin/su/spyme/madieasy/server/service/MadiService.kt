package su.spyme.madieasy.server.service

import io.micrometer.core.instrument.MeterRegistry
import io.micrometer.core.instrument.Timer
import su.spyme.madieasy.data.model.*
import su.spyme.madieasy.data.network.MadiApi
import su.spyme.madieasy.data.network.MadiNetworkException
import su.spyme.madieasy.data.parser.CalendarParser
import su.spyme.madieasy.data.parser.CurriculumParser
import su.spyme.madieasy.data.parser.ExamScheduleParser
import su.spyme.madieasy.data.parser.ScheduleParser
import su.spyme.madieasy.data.parser.TeacherScheduleParser
import su.spyme.madieasy.data.parser.WeekCalendarParser
import su.spyme.madieasy.data.parser.ZaochParser
import su.spyme.madieasy.server.cache.CacheService
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes

/**
 * Server-side facade over [MadiApi] with in-memory caching of parsed results.
 * All public methods return ready-to-serialize models from `:shared`.
 *
 * Every upstream call to raspisanie.madi.ru is timed under
 * `madi_upstream_seconds{task,outcome}` so the Grafana
 * dashboard sees per-endpoint latency / error rate. The timer wraps the
 * `loader` of `cache.getOrLoad`, so cache hits don't inflate the
 * histogram — only real network calls are counted.
 */
class MadiService(
    private val api: MadiApi,
    private val cache: CacheService,
    private val registry: MeterRegistry? = null,
) {
    // ---- Groups & schedule ----

    suspend fun getGroups(): List<Group> =
        cache.getOrLoad("groups", 12.hours) {
            timedUpstream("groups") { ScheduleParser.parseGroups(api.getGroupsHtml()) }
        }

    suspend fun getSchedule(groupId: Int): WeekSchedule =
        cache.getOrLoad("schedule:$groupId", 30.minutes) {
            timedUpstream("schedule") { ScheduleParser.parseSchedule(api.getScheduleHtml(groupId)) }
        }

    suspend fun getExamSchedule(groupId: Int): ExamScheduleState =
        cache.getOrLoad("exams:$groupId", 30.minutes) {
            timedUpstream("exams") { ExamScheduleParser.parse(api.getExamScheduleHtml(groupId)) }
        }

    suspend fun getWeekType(): WeekType =
        cache.getOrLoad("weekType", 30.minutes) {
            timedUpstream("weekType") { ScheduleParser.parseWeekType(api.getWeekType()) }
        }

    suspend fun getWeekCalendar(): List<WeekCalendarEntry> =
        cache.getOrLoad("weekCalendar", 12.hours) {
            timedUpstream("weekCalendar") { WeekCalendarParser.parse(api.getWeekCalendarHtml()) }
        }

    // ---- Calendar (academic process schedule) ----

    suspend fun getCalendarLevels(): List<EducationLevel> =
        cache.getOrLoad("calendarLevels", 12.hours) {
            timedUpstream("calendarLevels") {
                CalendarParser.parseEducationLevels(api.getCalendarLevelsHtml())
            }
        }

    suspend fun getCalendarSelectors(levelId: Int): CalendarSelectors =
        cache.getOrLoad("calendarSelectors:$levelId", 12.hours) {
            timedUpstream("calendarSelectors") {
                CalendarParser.parseSelectors(api.getCalendarSelectorsHtml(levelId))
            }
        }

    suspend fun getCalendar(selection: CalendarSelection): AcademicCalendar? {
        val key = "calendar:${selection.levelId}:${selection.yearId}:${selection.formId}:${selection.specialtyId}:${selection.courseNo}"
        val result = cache.getOrLoad(key, 12.hours) {
            timedUpstream("calendar") {
                val html = api.getCalendarHtml(
                    levelId = selection.levelId,
                    yearId = selection.yearId,
                    formId = selection.formId,
                    specialtyId = selection.specialtyId,
                    courseNo = selection.courseNo,
                )
                CalendarParser.parseCalendar(html) ?: AcademicCalendar(
                    meta = CalendarMeta("", "", "", "", 0, null, null),
                    holidays = emptyList(),
                    semesters = emptyList(),
                )
            }
        }
        // MADI returns an empty page for future years / non-existent combinations.
        // Don't keep that in cache — next attempt should hit MADI directly in case
        // the data appears later (or the user picks a saner combination).
        if (result.semesters.isEmpty() && result.meta.standard.isEmpty()) {
            cache.invalidate(key)
            return null
        }
        return result
    }

    // ---- Curriculum (working plan) ----

    suspend fun getCurriculumLevels(): List<EducationLevel> =
        cache.getOrLoad("curriculumLevels", 12.hours) {
            timedUpstream("curriculumLevels") {
                // Same HTML structure as calendar levels
                CalendarParser.parseEducationLevels(api.getCurriculumLevelsHtml())
            }
        }

    suspend fun getCurriculumSelectors(levelId: Int): CurriculumSelectors =
        cache.getOrLoad("curriculumSelectors:$levelId", 12.hours) {
            timedUpstream("curriculumSelectors") {
                CurriculumParser.parseSelectors(api.getCurriculumSelectorsHtml(levelId))
            }
        }

    suspend fun getCurriculum(selection: CurriculumSelection): Curriculum? {
        val key = "curriculum:${selection.levelId}:${selection.yearId}:${selection.formId}:${selection.specialtyId}:${selection.crsNo}:${selection.crsSem}"
        val result = cache.getOrLoad(key, 12.hours) {
            timedUpstream("curriculum") {
                val html = api.getCurriculumHtml(
                    levelId = selection.levelId,
                    yearId = selection.yearId,
                    formId = selection.formId,
                    specialtyId = selection.specialtyId,
                    crsNo = selection.crsNo,
                    crsSem = selection.crsSem,
                )
                CurriculumParser.parseCurriculum(html) ?: Curriculum(
                    meta = CurriculumMeta("", "", "", "", "", 0),
                    disciplines = emptyList(),
                )
            }
        }
        if (result.disciplines.isEmpty() && result.meta.standard.isEmpty()) {
            cache.invalidate(key)
            return null
        }
        return result
    }

    // ---- Teachers ----

    suspend fun getTeachers(): List<Teacher> =
        cache.getOrLoad("teachers", 12.hours) {
            timedUpstream("teachers") {
                TeacherScheduleParser.parseTeacherList(api.getTeacherListHtml())
            }
        }

    suspend fun getTeacherSchedule(prId: Int, prName: String): TeacherSchedule? =
        cache.getOrLoad("teacherSchedule:$prId", 30.minutes) {
            timedUpstream("teacherSchedule") {
                TeacherScheduleParser.parseSchedule(api.getTeacherScheduleHtml(prId, prName, yearId = 25, semNo = 2))
                    ?: TeacherSchedule(days = emptyList())
            }
        }

    suspend fun getTeacherExams(prId: Int, prName: String): ExamScheduleState =
        cache.getOrLoad("teacherExams:$prId", 30.minutes) {
            timedUpstream("teacherExams") {
                ExamScheduleParser.parse(api.getTeacherExamScheduleHtml(prId, prName, yearId = 25, semNo = 2))
            }
        }

    // ---- Zaoch ----

    suspend fun getZaochUrl(taskId: Int): String? =
        cache.getOrLoad("zaoch:$taskId", 12.hours) {
            timedUpstream("zaoch") {
                val html = api.getZaochScheduleHtml(taskId)
                ZaochParser.parseIframeUrl(html) ?: ""
            }
        }.takeIf { it.isNotEmpty() }

    /**
     * Wraps every real MADI HTTP call so the Prometheus histogram
     * `madi_upstream_seconds_bucket{task,outcome}` reflects upstream
     * latency separately from cache hits. `outcome` values:
     *
     * - `ok` — call returned and parser succeeded.
     * - `network_error` — `MadiNetworkException` (connection refused,
     *   DNS failure, TLS, read timeout, etc.). Distinguished from generic
     *   error because MADI dropping us is a known transient state.
     * - `error` — any other Throwable, including parser bugs.
     */
    private suspend inline fun <T> timedUpstream(task: String, block: () -> T): T {
        val r = registry ?: return block()
        val sample = Timer.start(r)
        return try {
            val result = block()
            sample.stop(r.timer("madi_upstream_seconds", "task", task, "outcome", "ok"))
            result
        } catch (e: MadiNetworkException) {
            sample.stop(r.timer("madi_upstream_seconds", "task", task, "outcome", "network_error"))
            throw e
        } catch (e: Throwable) {
            sample.stop(r.timer("madi_upstream_seconds", "task", task, "outcome", "error"))
            throw e
        }
    }
}
