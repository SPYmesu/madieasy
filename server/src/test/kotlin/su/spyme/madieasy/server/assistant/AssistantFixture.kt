package su.spyme.madieasy.server.assistant

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.respondError
import io.ktor.http.HttpStatusCode
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import kotlinx.datetime.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import su.spyme.madieasy.data.model.AcademicActivity
import su.spyme.madieasy.data.model.AcademicCalendar
import su.spyme.madieasy.data.model.ActivityType
import su.spyme.madieasy.data.model.CalendarMeta
import su.spyme.madieasy.data.model.CalendarSelection
import su.spyme.madieasy.data.model.DaySchedule
import su.spyme.madieasy.data.model.ExamScheduleState
import su.spyme.madieasy.data.model.Frequency
import su.spyme.madieasy.data.model.Group
import su.spyme.madieasy.data.model.Lesson
import su.spyme.madieasy.data.model.LessonType
import su.spyme.madieasy.data.model.SemesterSchedule
import su.spyme.madieasy.data.model.WeekCalendarEntry
import su.spyme.madieasy.data.model.WeekSchedule
import su.spyme.madieasy.data.model.WeekType
import su.spyme.madieasy.server.bot.GroupSchedules
import su.spyme.madieasy.server.cache.CacheService
import su.spyme.madieasy.server.kb.KnowledgeService
import su.spyme.madieasy.server.offlineMadi
import su.spyme.madieasy.server.rollcall.GroupRef
import su.spyme.madieasy.server.seed
import su.spyme.madieasy.server.service.ScheduleSnapshot
import su.spyme.madieasy.server.webapp.ZaochPages
import java.io.File
import kotlin.io.path.createTempDirectory

private val MOSCOW = TimeZone.of("Europe/Moscow")

/** Помощник на расписании одной группы; МАДИ недоступен, часы переводит тест. */
open class AssistantFixture {

    // Понедельник, числитель.
    var now = at(12, 0)
    fun at(hour: Int, minute: Int, day: Int = 12) = LocalDateTime(2026, 10, day, hour, minute).toInstant(MOSCOW)

    val group = Group(1, "2бАС1")
    val own = GroupRef("2бАС1", 1)
    private fun lesson(time: String, subject: String, type: LessonType, room: String, teacher: String, f: Frequency = Frequency.WEEKLY) =
        Lesson(time, subject, type, f, room, teacher)

    private val physics = lesson("11:35 - 13:05", "Физика", LessonType.LECTURE, "214", "Кашин А.В.")
    private val week = WeekSchedule(
        listOf(
            DaySchedule("Понедельник", listOf(
                physics,
                lesson("15:35 - 17:05", "Математический анализ", LessonType.PRACTICE, "301", "Строганов В.Ю."),
            )),
            DaySchedule("Вторник", listOf(lesson("08:15 - 09:45", "Физика", LessonType.LAB, "115л", "Зая П.П."))),
            DaySchedule("Среда", listOf(lesson("09:55 - 11:25", "Физика", LessonType.LECTURE, "220", "Кашин А.В.", Frequency.DENOMINATOR))),
            DaySchedule("Пятница", listOf(lesson("13:55 - 15:25", "История", LessonType.LECTURE, "", ""))),
        ),
    )
    val snapshot = ScheduleSnapshot(mapOf(group to week, Group(2, "2бАС2") to WeekSchedule(listOf(DaySchedule("Понедельник", listOf(physics))))), at(3, 30))

    val registry = SimpleMeterRegistry()
    private val cache = CacheService(registry) { now.toEpochMilliseconds() }
    private val kbDir: File = createTempDirectory("kb").toFile().apply {
        resolve("kb.jsonl").writeText(
            """{"post_id": 7, "date": "2026-09-01", "category": "документы", "question": "Как получить справку об обучении?", "answer": "Закажите её <онлайн> в [личном кабинете](https://lk.madi.ru/a?b=1&c=2) или смотрите [сессию](#/settings/exams)."}""",
        )
    }
    val weatherCalls = mutableListOf<String>()
    var weatherBody: String? = null

    fun assistant(madiKnows: Boolean = true, embedder: Embedder? = null, calendar: Boolean = true, night: ScheduleSnapshot? = snapshot, live: WeekSchedule = week, indexed: Boolean = true, exams: ExamScheduleState? = null, graph: Boolean = true): Assistant {
        if (madiKnows) {
            cache.seed("groups", snapshot.groups.keys.toList())
            cache.seed("schedule:1:2бАС1", live)
        }
        exams?.let { cache.seed("exams:1:2бАС1", it) }
        cache.seed("weekCalendar", listOf(
            WeekCalendarEntry(12, 10, 18, 10, WeekType.NUMERATOR), WeekCalendarEntry(19, 10, 25, 10, WeekType.DENOMINATOR),
            WeekCalendarEntry(26, 10, 1, 11, WeekType.NUMERATOR),
        ))
        val selection = CalendarSelection(2, 26, 1, 1, 2)
        if (calendar) for (g in snapshot.groups.keys) cache.seed("groupCalendar:${g.name}", if (graph) listOf(selection) else emptyList())
        cache.seed("calendar:2:26:1:1:2", AcademicCalendar(
            CalendarMeta("", "", "", "", 2, null, null), emptyList(),
            listOf(SemesterSchedule(3, listOf(
                AcademicActivity(LocalDate(2026, 9, 1), LocalDate(2026, 12, 27), ActivityType.THEORY, ""),
                AcademicActivity(LocalDate(2026, 12, 28), LocalDate(2027, 1, 24), ActivityType.EXAM_SESSION, ""),
                AcademicActivity(LocalDate(2027, 1, 25), LocalDate(2027, 2, 7), ActivityType.VACATION, ""),
                AcademicActivity(LocalDate(2027, 2, 8), LocalDate(2027, 5, 31), ActivityType.THEORY, ""),
            ))),
        ))
        val madi = offlineMadi(cache)
        val schedules = GroupSchedules(madi, { night }, { now }) { ZaochPages(emptyMap(), Instant.DISTANT_PAST) }
        val weather = Weather(HttpClient(MockEngine { r ->
            weatherCalls += r.url.toString()
            weatherBody?.let { respond(it) } ?: respondError(HttpStatusCode.BadGateway)
        })) { now }
        return Assistant(schedules, madi, KnowledgeService(kbDir).apply { embedder?.takeIf { indexed }?.let(::index) }, weather, registry, embedder, { night }) { now }
    }
}
