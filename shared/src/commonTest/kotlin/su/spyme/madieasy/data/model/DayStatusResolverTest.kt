package su.spyme.madieasy.data.model

import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class DayStatusResolverTest {

    // Осенний семестр 2026-2027 в том виде, в каком его отдаёт МАДИ:
    // теория, сессия, каникулы. Весенний ещё не заполнен.
    private val calendar = AcademicCalendar(
        meta = CalendarMeta(
            standard = "3++",
            level = "Бакалавриат",
            year = "2026 - 2027",
            form = "Дневная",
            course = 2,
            semester1Start = LocalDate(2026, 9, 1),
            semester2Start = LocalDate(2027, 2, 1)
        ),
        holidays = listOf(DateRange(LocalDate(2026, 11, 4), LocalDate(2026, 11, 4))),
        semesters = listOf(
            SemesterSchedule(
                number = 1,
                activities = listOf(
                    AcademicActivity(LocalDate(2026, 9, 1), null, ActivityType.SEMESTER_START, "Начало 1-го семестра"),
                    AcademicActivity(LocalDate(2026, 9, 1), LocalDate(2026, 12, 29), ActivityType.THEORY, "Теоретические занятия"),
                    AcademicActivity(LocalDate(2026, 12, 30), LocalDate(2027, 1, 23), ActivityType.EXAM_SESSION, "Экзаменационная сессия"),
                    AcademicActivity(LocalDate(2027, 1, 25), LocalDate(2027, 1, 30), ActivityType.VACATION, "Каникулы"),
                )
            )
        )
    )

    @Test
    fun `день до начала занятий — вне семестра`() {
        // Расписание на осень МАДИ публикует заранее, но пары идут с 1 сентября,
        // поэтому до начала семестра день расписания не показывает.
        assertEquals(DayStatus.NotInSemester, DayStatusResolver.resolve(LocalDate(2026, 8, 26), calendar))
    }

    @Test
    fun `первый день семестра — обычный`() {
        assertEquals(DayStatus.Regular, DayStatusResolver.resolve(LocalDate(2026, 9, 1), calendar))
    }

    @Test
    fun `день после конца учебного года остаётся вне семестра`() {
        assertEquals(DayStatus.NotInSemester, DayStatusResolver.resolve(LocalDate(2027, 9, 15), calendar))
    }

    // По части специальностей МАДИ выкладывает на осень только маркер начала
    // семестра, интервалов теории и сессии нет.
    private val bareAutumn = calendar.copy(
        semesters = listOf(
            SemesterSchedule(
                number = 1,
                activities = listOf(
                    AcademicActivity(LocalDate(2026, 9, 1), null, ActivityType.SEMESTER_START, "Начало 1-го семестра"),
                )
            ),
            calendar.semesters[0].copy(
                number = 2,
                activities = listOf(
                    AcademicActivity(LocalDate(2027, 2, 1), null, ActivityType.SEMESTER_START, "Начало 2-го семестра"),
                    AcademicActivity(LocalDate(2027, 2, 1), LocalDate(2027, 6, 3), ActivityType.THEORY, "Теоретические занятия"),
                )
            )
        )
    )

    @Test
    fun `семестр без интервалов идёт с даты своего начала`() {
        assertEquals(DayStatus.NotInSemester, DayStatusResolver.resolve(LocalDate(2026, 8, 26), bareAutumn))
        assertEquals(DayStatus.Regular, DayStatusResolver.resolve(LocalDate(2026, 9, 1), bareAutumn))
        assertEquals(DayStatus.Regular, DayStatusResolver.resolve(LocalDate(2026, 12, 15), bareAutumn))
    }

    @Test
    fun `семестр без интервалов идёт до дня перед началом следующего`() {
        // 30 января — суббота, последний день осени: ни одна активность его не покрывает,
        // день решает только правило «семестр без интервалов».
        assertEquals(DayStatus.Regular, DayStatusResolver.resolve(LocalDate(2027, 1, 30), bareAutumn))
        // С 1 февраля идёт теория весеннего семестра.
        assertEquals(DayStatus.Regular, DayStatusResolver.resolve(LocalDate(2027, 2, 1), bareAutumn))
    }

    @Test
    fun `семестр без интервалов не продолжается в новый учебный год`() {
        assertEquals(DayStatus.NotInSemester, DayStatusResolver.resolve(LocalDate(2027, 9, 15), bareAutumn))
    }

    // Так МАДИ отдаёт 2бАСУ на 2026-2027: таблица осеннего семестра пустая,
    // его начало есть только в шапке графика.
    private val noAutumn = calendar.copy(
        semesters = listOf(
            SemesterSchedule(
                number = 2,
                activities = listOf(
                    AcademicActivity(LocalDate(2027, 2, 1), null, ActivityType.SEMESTER_START, "Начало 2-го семестра"),
                    AcademicActivity(LocalDate(2027, 2, 1), LocalDate(2027, 6, 3), ActivityType.THEORY, "Теоретические занятия"),
                    AcademicActivity(LocalDate(2027, 6, 4), LocalDate(2027, 6, 22), ActivityType.EXAM_SESSION, "Экзаменационная сессия"),
                )
            )
        )
    )

    @Test
    fun `семестр без строк идёт с даты из шапки графика`() {
        assertEquals(DayStatus.NotInSemester, DayStatusResolver.resolve(LocalDate(2026, 8, 26), noAutumn))
        assertEquals(DayStatus.Regular, DayStatusResolver.resolve(LocalDate(2026, 10, 12), noAutumn))
        assertEquals(DayStatus.Regular, DayStatusResolver.resolve(LocalDate(2027, 2, 15), noAutumn))
        assertEquals(DayStatus.ExamSession, DayStatusResolver.resolve(LocalDate(2027, 6, 10), noAutumn))
    }

    @Test
    fun `посреди семестра без интервалов следующий период не показываем`() {
        assertEquals(null, noAutumn.currentPeriod(LocalDate(2026, 10, 12)))
    }

    @Test
    fun `до семестра без интервалов следующий период — его начало из шапки`() {
        val next = noAutumn.currentPeriod(LocalDate(2026, 8, 26))!!
        assertEquals(Triple(ActivityType.THEORY, LocalDate(2026, 9, 1), false), Triple(next.activity.type, next.activity.start, next.isNow))
        // Начало есть только маркером в самом графике, шапка не нужна.
        val bare = bareAutumn.currentPeriod(LocalDate(2026, 8, 26))!!
        assertEquals(LocalDate(2026, 9, 1), bare.activity.start)
    }

    @Test
    fun `день сессии — сессия`() {
        assertEquals(DayStatus.ExamSession, DayStatusResolver.resolve(LocalDate(2027, 1, 13), calendar))
    }

    @Test
    fun `праздник важнее теории`() {
        assertIs<DayStatus.Holiday>(DayStatusResolver.resolve(LocalDate(2026, 11, 4), calendar))
    }

    @Test
    fun `сессия по графику — ближайшая, пока не кончилась`() {
        assertEquals(LocalDate(2026, 12, 30), calendar.examSession(LocalDate(2026, 10, 7))!!.start)
        assertEquals(LocalDate(2026, 12, 30), calendar.examSession(LocalDate(2027, 1, 13))!!.start)
        assertEquals(null, calendar.examSession(LocalDate(2027, 1, 24)))
    }

    @Test
    fun `период графика — текущий, а в промежутке следующий`() {
        val now = calendar.currentPeriod(LocalDate(2026, 10, 7))!!
        assertEquals(ActivityType.THEORY to true, now.activity.type to now.isNow)
        assertEquals(LocalDate(2026, 12, 29), now.activity.end)
        // 24 января сессия уже кончилась, каникулы с 25-го.
        val next = calendar.currentPeriod(LocalDate(2027, 1, 24))!!
        assertEquals(ActivityType.VACATION to false, next.activity.type to next.isNow)
    }
}
