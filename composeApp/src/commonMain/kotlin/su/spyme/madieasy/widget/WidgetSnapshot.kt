package su.spyme.madieasy.widget

import kotlinx.coroutines.flow.first
import kotlinx.datetime.Clock
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.isoDayNumber
import kotlinx.datetime.plus
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.Serializable
import su.spyme.madieasy.data.model.AcademicCalendar
import su.spyme.madieasy.data.model.CustomThemeColors
import su.spyme.madieasy.data.model.DayStatus
import su.spyme.madieasy.data.model.DayStatusResolver
import su.spyme.madieasy.data.model.Exam
import su.spyme.madieasy.data.model.ExamScheduleState
import su.spyme.madieasy.data.model.ThemeMode
import su.spyme.madieasy.data.model.WeekSchedule
import su.spyme.madieasy.data.model.WeekType
import su.spyme.madieasy.data.model.allDayOn
import su.spyme.madieasy.data.model.lessonMinutes
import su.spyme.madieasy.data.model.lessonsOn
import su.spyme.madieasy.di.AppDependencies
import su.spyme.madieasy.ui.formatTime
import su.spyme.madieasy.ui.schedule.allDayLabel
import su.spyme.madieasy.ui.strings.Strings
import su.spyme.madieasy.ui.strings.dayMonth
import su.spyme.madieasy.ui.strings.stringsFor
import su.spyme.madieasy.ui.theme.DefaultThemeColors
import kotlin.time.Duration.Companion.minutes

/** Пара, готовая к показу; [startAt]/[endAt] — epoch ms, по ним iOS ведёт живой отсчёт. */
@Serializable
data class WidgetLesson(
    val time: String,
    val subject: String,
    val room: String,
    val teacher: String,
    val startAt: Long,
    val endAt: Long,
)

/** Что виджет показывает с момента [at] (epoch ms) до следующей записи. */
@Serializable
data class WidgetEntry(
    val at: Long,
    /** "" — сегодня, иначе «Завтра» / «Пн, 20 октября». */
    val day: String = "",
    val week: String = "",
    /** Все пары показываемого дня — большой виджет рисует их списком. */
    val lessons: List<WidgetLesson> = emptyList(),
    /** Пара в фокусе: идущая ([ongoing]) или ближайшая. -1 — вместо пар [message]. */
    val focus: Int = -1,
    val ongoing: Boolean = false,
    val message: String? = null,
    val detail: String? = null,
)

/**
 * Всё, что нужно виджету на неделю вперёд. Android берёт первую запись и
 * ставит будильник на вторую; iOS кладёт записи в timeline как есть.
 */
@Serializable
data class WidgetSnapshot(
    val group: String,
    val nowLabel: String,
    val nextLabel: String,
    val pastLabel: String,
    /** Палитры приложения: при теме «Системная» разные, иначе одинаковые. */
    val light: CustomThemeColors,
    val dark: CustomThemeColors,
    val entries: List<WidgetEntry>,
    /** Epoch ms конца последнего посчитанного дня; после него iOS показывает [expiredLabel]. 0 – без срока. */
    val validUntil: Long = 0,
    val expiredLabel: String = "",
)

/** Исходные данные виджета; без чтения хранилища, чтобы считать в тестах. */
class WidgetInput(
    val schedule: WeekSchedule?,
    val calendar: AcademicCalendar?,
    val exams: List<Exam>,
    val weekType: (LocalDate) -> WeekType,
    val strings: Strings,
    val tz: TimeZone,
) {
    private class Slot(val lesson: WidgetLesson, val startMin: Int, val endMin: Int)

    /** Что за дата: пары, особый статус (сессия/каникулы/…), полнодневное занятие или ничего. */
    private sealed interface DayView {
        class Pairs(val slots: List<Slot>) : DayView
        class Status(val title: String, val detail: String?) : DayView
        class AllDay(val title: String, val label: String) : DayView
        object Empty : DayView
    }

    /** Что показывать в момент [at]. */
    fun entryAt(at: Instant): WidgetEntry {
        val ms = at.toEpochMilliseconds()
        if (schedule == null) return WidgetEntry(ms, message = strings.text("widgetOpenApp"))
        val now = at.toLocalDateTime(tz)
        val today = now.date
        val min = now.hour * 60 + now.minute
        val week = weekLabel(today)
        return when (val view = dayView(today)) {
            is DayView.Pairs -> {
                val slots = view.slots
                val lessons = slots.map { it.lesson }
                val ongoing = slots.indexOfFirst { min >= it.startMin && min < it.endMin }
                val upcoming = slots.indexOfFirst { it.startMin > min }
                when {
                    ongoing >= 0 -> WidgetEntry(ms, "", week, lessons, ongoing, ongoing = true)
                    // До первой пары и в окне между парами — ближайшая.
                    upcoming >= 0 -> WidgetEntry(ms, "", week, lessons, upcoming)
                    // Пары кончились: первый час держим «сегодня», потом — что дальше.
                    min < slots.maxOf { it.endMin } + GRACE_MIN ->
                        WidgetEntry(ms, "", week, message = strings.text("widgetLessonsOver"))
                    else -> nextDayEntry(ms, today)
                }
            }
            is DayView.Status -> WidgetEntry(ms, message = view.title, detail = view.detail)
            is DayView.AllDay -> WidgetEntry(ms, "", week, message = view.title, detail = view.label)
            DayView.Empty -> nextDayEntry(ms, today)
        }
    }

    /**
     * Записи от [now] на [days] дней вперёд: на каждую границу пары, на час
     * после последней пары и на полночь. Подряд одинаковые схлопываются —
     * следующая запись всегда означает, что картинка поменялась.
     */
    fun timeline(now: Instant, days: Int = 7): List<WidgetEntry> {
        val today = now.toLocalDateTime(tz).date
        val moments = (0..days).flatMap { i ->
            val date = today.plus(i, DateTimeUnit.DAY)
            val start = date.atStartOfDayIn(tz)
            val slots = (dayView(date) as? DayView.Pairs)?.slots.orEmpty()
            val marks = slots.flatMap { listOf(it.startMin, it.endMin) } +
                listOfNotNull(slots.maxOfOrNull { it.endMin + GRACE_MIN })
            listOf(start) + marks.map { start + it.minutes }
        }.filter { it > now }.distinct().sorted()
        val entries = mutableListOf(entryAt(now))
        for (moment in moments) {
            val entry = entryAt(moment)
            if (entry.copy(at = 0) != entries.last().copy(at = 0)) entries += entry
        }
        return entries
    }

    /** Пара, идущая в [at], а если её нет – ближайшая после; ищем на две недели вперёд. */
    fun lessonAt(at: Instant): WidgetLesson? = lessonsFrom(at).firstOrNull()

    /** Ближайшая ещё не начавшаяся пара: идущую в [now] пропускает. */
    fun nextLesson(now: Instant): WidgetLesson? =
        lessonsFrom(now).firstOrNull { it.startAt > now.toEpochMilliseconds() }

    /** Пары даты [date]; без пар – [WidgetEntry.message] с причиной, соседние дни не подставляются. */
    fun dayAt(date: LocalDate): WidgetEntry {
        val ms = date.atStartOfDayIn(tz).toEpochMilliseconds()
        if (schedule == null) return WidgetEntry(ms, message = strings.text("widgetOpenApp"))
        return when (val view = dayView(date)) {
            is DayView.Pairs -> WidgetEntry(ms, "", weekLabel(date), view.slots.map { it.lesson })
            is DayView.Status -> WidgetEntry(ms, message = view.title, detail = view.detail)
            is DayView.AllDay -> WidgetEntry(ms, "", weekLabel(date), message = view.title, detail = view.label)
            DayView.Empty -> WidgetEntry(ms, message = strings.noLessons)
        }
    }

    private fun lessonsFrom(at: Instant): Sequence<WidgetLesson> {
        val today = at.toLocalDateTime(tz).date
        val ms = at.toEpochMilliseconds()
        return (0..14).asSequence()
            .flatMap { (dayView(today.plus(it, DateTimeUnit.DAY)) as? DayView.Pairs)?.slots.orEmpty() }
            .map { it.lesson }
            .filter { it.endAt > ms }
    }

    private fun nextDayEntry(ms: Long, today: LocalDate): WidgetEntry {
        for (i in 1..14) {
            val date = today.plus(i, DateTimeUnit.DAY)
            val day = dayLabel(today, date)
            when (val view = dayView(date)) {
                is DayView.Pairs -> return WidgetEntry(ms, day, weekLabel(date), view.slots.map { it.lesson }, 0)
                is DayView.Status -> return WidgetEntry(ms, day, message = view.title, detail = view.detail)
                is DayView.AllDay -> return WidgetEntry(ms, day, weekLabel(date), message = view.title, detail = view.label)
                DayView.Empty -> {}
            }
        }
        return WidgetEntry(ms, message = strings.noLessons)
    }

    /** Особые статусы графика важнее недельного шаблона: в эти дни пар нет. */
    private fun dayView(date: LocalDate): DayView {
        val schedule = schedule ?: return DayView.Empty
        return when (val status = DayStatusResolver.resolve(date, calendar)) {
            DayStatus.Weekend -> DayView.Empty
            is DayStatus.Holiday -> DayView.Status(strings.dayStatusHoliday, status.rangeText)
            is DayStatus.Vacation -> DayView.Status(strings.dayStatusVacation, status.rawTitle)
            is DayStatus.Internship -> DayView.Status(strings.dayStatusInternship, status.rawTitle)
            DayStatus.ExamSession -> DayView.Status(strings.dayStatusExamSession, nextExamText(date))
            DayStatus.NotInSemester -> DayView.Status(strings.dayStatusNotInSemester, null)
            DayStatus.Regular -> {
                val week = weekType(date)
                val dayStart = date.atStartOfDayIn(tz)
                val slots = schedule.lessonsOn(date, week).mapNotNull { l ->
                    val (s, e) = lessonMinutes(l.time) ?: return@mapNotNull null
                    val lesson = WidgetLesson(
                        time = "${formatTime(s / 60, s % 60)}–${formatTime(e / 60, e % 60)}",
                        subject = l.subject,
                        room = l.room,
                        teacher = l.teacher.replace(Regex("\\s+"), " "),
                        startAt = (dayStart + s.minutes).toEpochMilliseconds(),
                        endAt = (dayStart + e.minutes).toEpochMilliseconds(),
                    )
                    Slot(lesson, s, e)
                }.sortedBy { it.startMin }
                // День без пар, но с полнодневным занятием — показываем его.
                val allDay = schedule.allDayOn(date, week).firstOrNull()
                when {
                    slots.isNotEmpty() -> DayView.Pairs(slots)
                    allDay != null -> DayView.AllDay(allDay.title, allDayLabel(allDay, strings))
                    else -> DayView.Empty
                }
            }
        }
    }

    /** «Предмет — 15 июня, 10:00» для ближайшего с [date] экзамена. */
    private fun nextExamText(date: LocalDate): String? {
        val next = exams.sortedBy { it.dateTime }.firstOrNull { it.date >= date } ?: return null
        return "${next.subject} — ${strings.dayMonth(next.date)}, ${formatTime(next.dateTime.hour, next.dateTime.minute)}"
    }

    private fun weekLabel(date: LocalDate): String = when (weekType(date)) {
        WeekType.NUMERATOR -> strings.numerator
        WeekType.DENOMINATOR -> strings.denominator
        WeekType.UNKNOWN -> ""
    }

    private fun dayLabel(today: LocalDate, date: LocalDate): String =
        if (date == today.plus(1, DateTimeUnit.DAY)) strings.text("tomorrow").replaceFirstChar { it.uppercase() }
        else "${strings.daysShort[date.dayOfWeek.isoDayNumber - 1].lowercase().replaceFirstChar { it.uppercase() }}, ${strings.dayMonth(date)}"

    companion object {
        /** Сколько «доживает» закончившийся учебный день. */
        const val GRACE_MIN = 60
    }
}

/** Пары выбранной группы из кэша приложения; сеть не трогает. Читают виджет и функции ассистента. */
suspend fun loadWidgetInput(): WidgetInput {
    val settings = AppDependencies.settingsRepository.settings.first()
    val strings = stringsFor(settings.language)
    val repo = AppDependencies.scheduleRepository
    // Кэш один на всех и при смене группы не чистится: после перехода на другую
    // группу, преподавателя или заочку виджет показывал бы пары прежней группы.
    val selected = repo.getSelectedGroup()
    val cached = repo.getCachedSchedule()?.takeIf { selected != null && it.group.id == selected.id }
    val cachedExams = repo.getCachedExamSchedule()?.takeIf { selected != null && it.groupId == selected.id }
    val weekCalendar = repo.getCachedWeekCalendar()
    // Тип недели в кэше относится к неделе, когда его записали.
    val (cachedType, cachedTypeDate) = repo.getCachedWeekTypeWithDate()
    val typeDate = cachedTypeDate ?: su.spyme.madieasy.data.model.madiToday()
    return WidgetInput(
        schedule = cached?.schedule,
        calendar = AppDependencies.calendarRepository.getCachedCalendar()?.calendar,
        exams = (cachedExams?.state as? ExamScheduleState.Ready)?.exams.orEmpty(),
        weekType = { date ->
            if (!weekCalendar.isNullOrEmpty()) repo.getWeekTypeFromCalendar(date, weekCalendar)
            // Без календаря недель тип кеша относится к неделе записи, другие даты сдвигаем по чётности.
            else su.spyme.madieasy.data.model.weekTypeForDate(typeDate, date, cachedType)
        },
        strings = strings,
        tz = su.spyme.madieasy.data.model.MadiTimeZone,
    )
}

/** Собирает снимок виджета из кэша приложения; сеть не трогает. */
suspend fun loadWidgetSnapshot(now: Instant = Clock.System.now(), days: Int = 7): WidgetSnapshot {
    val settingsRepo = AppDependencies.settingsRepository
    val settings = settingsRepo.settings.first()
    val strings = stringsFor(settings.language)
    val selected = AppDependencies.scheduleRepository.getSelectedGroup()
    val input = loadWidgetInput()
    val (light, dark) = when (settings.themeMode) {
        ThemeMode.SYSTEM -> DefaultThemeColors.Light to DefaultThemeColors.Dark
        ThemeMode.LIGHT -> DefaultThemeColors.Light to DefaultThemeColors.Light
        ThemeMode.DARK -> DefaultThemeColors.Dark to DefaultThemeColors.Dark
        ThemeMode.CUSTOM -> settingsRepo.customColorsFlow.first().let { it to it }
    }
    return WidgetSnapshot(
        group = selected?.name ?: "MadiEasy",
        nowLabel = strings.text("widgetNow"),
        nextLabel = strings.text("widgetNext"),
        pastLabel = strings.text("widgetPastLessons"),
        light = light,
        dark = dark,
        entries = input.timeline(now, days),
        validUntil = now.toLocalDateTime(input.tz).date.plus(days + 1, DateTimeUnit.DAY)
            .atStartOfDayIn(input.tz).toEpochMilliseconds(),
        expiredLabel = strings.text("widgetExpired"),
    )
}
