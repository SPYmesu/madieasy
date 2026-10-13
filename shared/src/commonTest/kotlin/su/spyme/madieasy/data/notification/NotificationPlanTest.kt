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

    /** Пары одной среды (14 октября 2026) на каждую неделю; план считается во вторник 13-го. */
    private fun planDay(
        times: List<String>,
        settings: NotificationSettings,
        now: String = "2026-10-13T00:00:00Z",
    ) = planNotifications(
        WeekSchedule(listOf(DaySchedule("Среда", times.mapIndexed { i, t -> lesson(t, "П${i + 1}", Frequency.WEEKLY) }))),
        currentWeekType = WeekType.DENOMINATOR, weekCalendar = emptyList(), calendar = null,
        settings = settings, now = Instant.parse(now), tz = moscow,
    ).map { it.title to Instant.fromEpochMilliseconds(it.triggerAtMillis).toLocalDateTime(moscow).toString() }

    private val afterGapOnly = NotificationSettings(afterGapEnabled = true, afterGapMinutes = 10)

    @Test
    fun gapOf29MinutesGivesNoAfterGapNotification() {
        assertEquals(emptyList(), planDay(listOf("08:00 - 09:30", "09:59 - 11:00"), afterGapOnly))
    }

    @Test
    fun gapOf30MinutesNotifiesBeforeNextLessonByConfiguredMinutes() {
        val times = listOf("08:00 - 09:30", "10:00 - 11:30")
        assertEquals(listOf("П2" to "2026-10-14T09:50"), planDay(times, afterGapOnly))
        assertEquals(listOf("П2" to "2026-10-14T09:45"), planDay(times, afterGapOnly.copy(afterGapMinutes = 15)))
    }

    @Test
    fun firstLessonOfDayIsNeverAfterGap() {
        assertEquals(emptyList(), planDay(listOf("08:00 - 09:30"), afterGapOnly))
    }

    @Test
    fun gapsAreCountedBetweenNeighbouringLessonsOnly() {
        // Между П1 и П2 окна нет, между П2 и П3 — час: уведомление только перед П3.
        val times = listOf("08:00 - 09:30", "09:40 - 11:10", "12:10 - 13:40")
        assertEquals(listOf("П3" to "2026-10-14T12:00"), planDay(times, afterGapOnly))
    }

    @Test
    fun notificationExactlyAtNowIsNotScheduled() {
        val first = NotificationSettings(firstLessonEnabled = true, firstLessonMinutes = 30)
        // 08:15 по Москве минус 30 минут — 07:45 MSK, то есть 04:45 UTC.
        assertEquals(emptyList(), planDay(listOf("08:15 - 09:45"), first, now = "2026-10-14T04:45:00Z"))
        assertEquals(
            listOf("П1" to "2026-10-14T07:45"),
            planDay(listOf("08:15 - 09:45"), first, now = "2026-10-14T04:44:59.999Z"),
        )
    }

    @Test
    fun holidayIsSkipped() {
        // Понедельник 19 октября (знаменатель); среда 21-го — праздник.
        assertEquals(emptyList(), plan("2026-10-19T09:00:00Z", calendar))
        assertEquals(listOf("Знаменатель" to "2026-10-21T09:25"), plan("2026-10-19T09:00:00Z"))
    }
}
