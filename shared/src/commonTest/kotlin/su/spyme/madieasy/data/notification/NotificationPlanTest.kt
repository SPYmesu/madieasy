package su.spyme.madieasy.data.notification

import kotlinx.datetime.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import su.spyme.madieasy.data.model.*
import kotlin.test.Test
import kotlin.test.assertEquals

class NotificationPlanTest {

    private val moscow = TimeZone.of("Europe/Moscow")

    private fun lesson(time: String, subject: String, freq: Frequency) =
        Lesson(time, subject, LessonType.PRACTICE, freq, "617л", "")

    // Среда: в числитель первая пара в 08:15, в знаменатель — в 09:55.
    private val schedule = WeekSchedule(listOf(DaySchedule("Среда", listOf(
        lesson("08:15 - 09:45", "Числитель", Frequency.NUMERATOR),
        lesson("09:55 - 11:25", "Знаменатель", Frequency.DENOMINATOR),
    ))))

    private val calendar = AcademicCalendar(
        meta = CalendarMeta("3++", "Бакалавриат", "2026 - 2027", "Дневная", 2,
            LocalDate(2026, 9, 1), LocalDate(2027, 2, 1)),
        holidays = listOf(DateRange(LocalDate(2026, 10, 21), LocalDate(2026, 10, 21))),
        semesters = listOf(SemesterSchedule(1, listOf(
            AcademicActivity(LocalDate(2026, 9, 1), LocalDate(2026, 12, 29), ActivityType.THEORY, "Теория"),
        ))),
    )

    private fun plan(now: String, calendar: AcademicCalendar? = null) = planNotifications(
        schedule, currentWeekType = WeekType.DENOMINATOR, weekCalendar = emptyList(), calendar = calendar,
        settings = NotificationSettings(firstLessonEnabled = true, firstLessonMinutes = 30),
        now = Instant.parse(now), tz = moscow,
    ).map { it.title to it.triggerAtMillis.let { ms -> Instant.fromEpochMilliseconds(ms).toLocalDateTime(moscow).toString() } }

    @Test
    fun nextWeekGetsItsOwnWeekType() {
        // Четверг 8 октября, неделя знаменателя: среда 14-го — уже числитель.
        assertEquals(listOf("Числитель" to "2026-10-14T07:45"), plan("2026-10-08T09:00:00Z"))
    }

    @Test
    fun holidayIsSkipped() {
        // Понедельник 19 октября (знаменатель); среда 21-го — праздник.
        assertEquals(emptyList(), plan("2026-10-19T09:00:00Z", calendar))
        assertEquals(listOf("Знаменатель" to "2026-10-21T09:25"), plan("2026-10-19T09:00:00Z"))
    }
}
