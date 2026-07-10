package su.spyme.madieasy.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.util.TypedValue
import android.view.View
import android.widget.RemoteViews
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import su.spyme.madieasy.MainActivity
import su.spyme.madieasy.R
import su.spyme.madieasy.di.AppDependencies
import su.spyme.madieasy.data.model.AcademicCalendar
import su.spyme.madieasy.data.model.DayStatus
import su.spyme.madieasy.data.model.DayStatusResolver
import su.spyme.madieasy.data.model.Exam
import su.spyme.madieasy.data.model.ExamScheduleState
import su.spyme.madieasy.data.model.Frequency
import su.spyme.madieasy.data.model.Lesson
import su.spyme.madieasy.data.model.WeekSchedule
import su.spyme.madieasy.data.model.WeekType
import kotlinx.datetime.*

class ScheduleWidget : AppWidgetProvider() {

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        val pendingResult = goAsync()
        scope.launch {
            try {
                ids.forEach { id -> updateWidget(context, manager, id) }
                runCatching { scheduleNextRefresh(context) }
                reportWidgetUpdate(trigger = "onUpdate", outcome = "ok", count = ids.size)
            } finally {
                pendingResult.finish()
            }
        }
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        manager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: Bundle
    ) {
        // Пользователь изменил размер — перерисовать (высота 1 → одна пара).
        val pendingResult = goAsync()
        scope.launch {
            try {
                updateWidget(context, manager, appWidgetId)
            } finally {
                pendingResult.finish()
            }
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        if (intent.action == ACTION_REFRESH) {
            val pendingResult = goAsync()
            scope.launch {
                try {
                    val manager = AppWidgetManager.getInstance(context)
                    val ids = manager.getAppWidgetIds(ComponentName(context, ScheduleWidget::class.java))
                    ids.forEach { id -> updateWidget(context, manager, id) }
                    // Алярм одноразовый — перевзводим на следующую границу.
                    runCatching { scheduleNextRefresh(context) }
                    reportWidgetUpdate(trigger = "manual", outcome = "ok", count = ids.size)
                } finally {
                    pendingResult.finish()
                }
            }
        }
    }

    private fun reportWidgetUpdate(trigger: String, outcome: String, count: Int) {
        runCatching {
            AppDependencies.analytics.event(
                name = "widget_updated",
                extra = mapOf(
                    "trigger" to kotlinx.serialization.json.JsonPrimitive(trigger),
                    "outcome" to kotlinx.serialization.json.JsonPrimitive(outcome),
                    "count" to kotlinx.serialization.json.JsonPrimitive(count),
                ),
            )
        }
    }

    private suspend fun updateWidget(context: Context, manager: AppWidgetManager, widgetId: Int) {
        val views = RemoteViews(context.packageName, R.layout.widget_schedule)

        val openIntent = Intent(context, MainActivity::class.java)
        val openPi = PendingIntent.getActivity(
            context, 0, openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        views.setOnClickPendingIntent(R.id.widget_root, openPi)

        try {
            val repo = AppDependencies.scheduleRepository
            val group = repo.getSelectedGroup()
            val schedule = repo.getCachedSchedule()?.schedule

            views.setTextViewText(R.id.widget_group, group?.name ?: "MadiEasy")

            // Размер известен только в рантайме — подбираем кегль под
            // объём. Считаем до ветвлений, чтобы масштаб достался и пустым
            // состояниям.
            // Портрет: ширина ≈ MAX_WIDTH, высота ≈ MIN_HEIGHT (ландшафтные
            // MIN_WIDTH/MAX_HEIGHT нам не годятся — в них текст вылезает).
            // Классифицируем 1/2 строки по MAX_HEIGHT — верхняя граница
            // надёжно отличает 1 клетку от 2.
            val opts = manager.getAppWidgetOptions(widgetId)
            val maxH = opts.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 0)
            val minH = opts.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 0)
            val maxW = opts.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, 0)
            val minW = opts.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 0)
            val singleRow = maxH in 1 until SINGLE_ROW_MAX_DP
            val portraitH = if (minH > 0) minH else maxH
            val portraitW = if (maxW > 0) maxW else minW
            applyTextScale(views, textScale(portraitH, portraitW, singleRow))

            if (schedule == null) {
                setEmpty(views, "Откройте приложение", "")
                manager.updateAppWidget(widgetId, views)
                return
            }

            val weekCalendar = repo.getCachedWeekCalendar()
            val cachedType = repo.getCachedWeekType()
            fun typeFor(date: LocalDate): WeekType =
                if (!weekCalendar.isNullOrEmpty()) repo.getWeekTypeFromCalendar(date, weekCalendar) else cachedType

            // График учебного процесса — сессия/каникулы/практика/праздники.
            // Если не настроен, resolveDay всё сведёт к Regular — поведение
            // остаётся прежним.
            val academicCal = AppDependencies.calendarRepository.getCachedCalendar()?.calendar

            val now = Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault())
            val today = now.date
            val currentMin = now.hour * 60 + now.minute

            when (val todayView = resolveDay(today, schedule, academicCal, typeFor(today))) {
                // Сегодня особый день — сессия/каникулы/практика/праздник/вне семестра.
                is DayView.Status -> renderStatus(views, "", enrichStatus(todayView, today, academicCal))

                is DayView.Pairs -> {
                    val slots = todayView.slots
                    val ongoing = slots.firstOrNull { currentMin in it.startMin..it.endMin }
                    val upcoming = slots.filter { it.startMin > currentMin }
                    val header = headerLabel("", typeFor(today))
                    when {
                        // Идёт пара — текущая + следующая.
                        ongoing != null ->
                            renderPairs(views, listOf(ongoing) + upcoming.take(1), currentMin, true, singleRow, header)
                        // Ещё не начались (или окно между парами) — две следующие.
                        upcoming.isNotEmpty() ->
                            renderPairs(views, upcoming.take(2), currentMin, true, singleRow, header)
                        // Пары кончились: первый час держим «сегодня», потом — что дальше.
                        currentMin < slots.maxOf { it.endMin } + GRACE_MIN ->
                            setEmpty(views, "Пары закончились", header)
                        else ->
                            renderNextDay(views, today, schedule, academicCal, ::typeFor, currentMin, singleRow)
                    }
                }

                // Сегодня без пар (выходной / пустой день) — показываем, что дальше.
                DayView.Empty ->
                    renderNextDay(views, today, schedule, academicCal, ::typeFor, currentMin, singleRow)
            }

        } catch (_: Exception) {
            views.setTextViewText(R.id.widget_group, "MadiEasy")
            setEmpty(views, "Ошибка загрузки", "")
        }

        manager.updateAppWidget(widgetId, views)
    }

    private fun bindSlot(
        views: RemoteViews,
        timeId: Int, countdownId: Int, subjectId: Int, roomId: Int, teacherId: Int,
        slot: Slot, currentMin: Int, sameDay: Boolean
    ) {
        views.setTextViewText(timeId, slot.lesson.time)
        val countdown = when {
            !sameDay -> ""
            currentMin in slot.startMin..slot.endMin -> "осталось ${formatMin(slot.endMin - currentMin)}"
            slot.startMin > currentMin -> "через ${formatMin(slot.startMin - currentMin)}"
            else -> ""
        }
        views.setTextViewText(countdownId, countdown)
        views.setTextViewText(subjectId, slot.lesson.subject)
        views.setTextViewText(roomId, slot.lesson.room)
        views.setTextViewText(teacherId, slot.lesson.teacher.replace(Regex("\\s+"), " "))
    }

    private fun setEmpty(views: RemoteViews, msg: String, weekLabel: String) {
        views.setViewVisibility(R.id.widget_lesson1, View.GONE)
        views.setViewVisibility(R.id.widget_lesson2, View.GONE)
        views.setViewVisibility(R.id.widget_empty, View.VISIBLE)
        views.setTextViewText(R.id.widget_empty, msg)
        views.setTextViewText(R.id.widget_week_type, weekLabel)
    }

    private fun renderPairs(
        views: RemoteViews, slots: List<Slot>, currentMin: Int,
        sameDay: Boolean, singleRow: Boolean, weekLabel: String
    ) {
        // Высота 1 клетка — только первая пара (текущая / первая следующая).
        val display = if (singleRow) slots.take(1) else slots.take(2)
        views.setTextViewText(R.id.widget_week_type, weekLabel)
        views.setViewVisibility(R.id.widget_empty, View.GONE)
        bindSlot(
            views, R.id.widget_time1, R.id.widget_countdown1, R.id.widget_subject1,
            R.id.widget_room1, R.id.widget_teacher1, display[0], currentMin, sameDay
        )
        views.setViewVisibility(R.id.widget_lesson1, View.VISIBLE)
        if (display.size >= 2) {
            bindSlot(
                views, R.id.widget_time2, R.id.widget_countdown2, R.id.widget_subject2,
                R.id.widget_room2, R.id.widget_teacher2, display[1], currentMin, sameDay
            )
            views.setViewVisibility(R.id.widget_lesson2, View.VISIBLE)
        } else {
            views.setViewVisibility(R.id.widget_lesson2, View.GONE)
        }
    }

    private fun renderStatus(views: RemoteViews, dayLabel: String, status: DayView.Status) {
        val head = if (dayLabel.isEmpty()) status.title else "$dayLabel — ${status.title}"
        val msg = if (status.subtitle.isNullOrBlank()) head else "$head\n${status.subtitle}"
        setEmpty(views, msg, "")
    }

    /** В день сессии подставляем в подзаголовок ближайший экзамен. */
    private suspend fun enrichStatus(
        status: DayView.Status, today: LocalDate, academicCal: AcademicCalendar?
    ): DayView.Status {
        if (DayStatusResolver.resolve(today, academicCal) != DayStatus.ExamSession) return status
        val exams = (AppDependencies.scheduleRepository.getCachedExamSchedule()?.state
            as? ExamScheduleState.Ready)?.exams.orEmpty()
        val text = nextExamText(exams, today) ?: return status
        return status.copy(subtitle = text)
    }

    /** Ближайший будущий день с содержимым: пары или особый статус. */
    private fun renderNextDay(
        views: RemoteViews, today: LocalDate, schedule: WeekSchedule,
        academicCal: AcademicCalendar?, typeFor: (LocalDate) -> WeekType,
        currentMin: Int, singleRow: Boolean
    ) {
        val nd = nextDay(today, schedule, academicCal, typeFor)
        if (nd == null) {
            setEmpty(views, "Нет пар", "")
            return
        }
        val (date, view) = nd
        val label = dayLabel(today, date)
        when (view) {
            is DayView.Status -> renderStatus(views, label, view)
            is DayView.Pairs ->
                renderPairs(views, view.slots, currentMin, false, singleRow, headerLabel(label, typeFor(date)))
            DayView.Empty -> setEmpty(views, "Нет пар", "")
        }
    }

    /** Первый будущий день (до 2 недель), у которого есть что показать. */
    private fun nextDay(
        today: LocalDate, schedule: WeekSchedule,
        academicCal: AcademicCalendar?, typeFor: (LocalDate) -> WeekType
    ): Pair<LocalDate, DayView>? {
        for (i in 1..14) {
            val date = today.plus(i, DateTimeUnit.DAY)
            val view = resolveDay(date, schedule, academicCal, typeFor(date))
            if (view !is DayView.Empty) return date to view
        }
        return null
    }

    /**
     * Множитель кегля. Текст растёт равномерно (и в высоту, и в ширину),
     * поэтому «влезает» = min(запас по высоте, запас по ширине): узкий 2×2
     * ограничен шириной → базовый кегль, широкий 2×4 — высотой → крупнее.
     * Baseline'ы — сколько контент занимает при базовых размерах; их и
     * подкручиваем по факту на устройстве. Потолок 1.4 — консервативно,
     * чтобы крупный текст гарантированно не вылезал за 2 клетки.
     */
    private fun textScale(portraitH: Int, portraitW: Int, singleRow: Boolean): Float {
        val hBase = if (singleRow) 92f else 168f
        val hScale = if (portraitH > 0) portraitH / hBase else 1f
        val wScale = if (portraitW > 0) portraitW / 190f else 1f
        return minOf(hScale, wScale).coerceIn(1f, 1.4f)
    }

    private fun applyTextScale(views: RemoteViews, scale: Float) {
        fun set(id: Int, baseSp: Float) =
            views.setTextViewTextSize(id, TypedValue.COMPLEX_UNIT_SP, baseSp * scale)
        set(R.id.widget_group, 12f)
        set(R.id.widget_week_type, 10f)
        set(R.id.widget_empty, 14f)
        set(R.id.widget_time1, 13f)
        set(R.id.widget_countdown1, 10f)
        set(R.id.widget_subject1, 13f)
        set(R.id.widget_room1, 12f)
        set(R.id.widget_teacher1, 11f)
        set(R.id.widget_time2, 13f)
        set(R.id.widget_countdown2, 10f)
        set(R.id.widget_subject2, 13f)
        set(R.id.widget_room2, 12f)
        set(R.id.widget_teacher2, 11f)
    }

    private fun headerLabel(dayLabel: String, type: WeekType): String {
        val t = when (type) {
            WeekType.NUMERATOR -> "Числ."
            WeekType.DENOMINATOR -> "Знам."
            WeekType.UNKNOWN -> ""
        }
        return listOf(dayLabel, t).filter { it.isNotEmpty() }.joinToString(" · ")
    }

    private fun dayLabel(today: LocalDate, date: LocalDate): String {
        if (date == today.plus(1, DateTimeUnit.DAY)) return "Завтра"
        return SHORT_WEEKDAYS[date.dayOfWeek.isoDayNumber - 1]
    }

    companion object {
        const val ACTION_REFRESH = "su.spyme.madieasy.WIDGET_REFRESH"

        private const val GRACE_MIN = 60          // сколько «доживает» закончившийся день
        private const val SINGLE_ROW_MAX_DP = 130 // ниже этой высоты показываем одну пару
        private val DAY_NAMES = listOf("понедельник", "вторник", "среда", "четверг", "пятница", "суббота")
        private val SHORT_WEEKDAYS = listOf("Пн", "Вт", "Ср", "Чт", "Пт", "Сб", "Вс")
        private val MONTHS_GEN = listOf(
            "января", "февраля", "марта", "апреля", "мая", "июня",
            "июля", "августа", "сентября", "октября", "ноября", "декабря"
        )

        /** «Предмет — 15 июня, 10:00» для ближайшего с [date] экзамена. */
        private fun nextExamText(exams: List<Exam>, date: LocalDate): String? {
            val next = exams.sortedBy { it.dateTime }.firstOrNull { it.date >= date } ?: return null
            val t = next.dateTime
            val time = "${t.hour.toString().padStart(2, '0')}:${t.minute.toString().padStart(2, '0')}"
            return "${next.subject} — ${next.date.dayOfMonth} ${MONTHS_GEN[next.date.monthNumber - 1]}, $time"
        }

        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        // requestUpdate дёргается из нескольких мест за один пользова-
        // тельский экшен: refreshWeekTypeInBackground, конец
        // refreshFromNetwork, любой ручной refresh. Виджету хватает
        // одной перерисовки — поэтому схлопываем пачку вызовов в один
        // broadcast не чаще раза в 5 секунд. И logcat не будет
        // забит WIDGET_REFRESH-спамом, и домашний экран не станет
        // перерисовываться 10 раз в секунду.
        @Volatile private var lastBroadcastMs: Long = 0L
        private const val THROTTLE_MS = 5_000L

        fun requestUpdate(context: Context) {
            val now = System.currentTimeMillis()
            if (now - lastBroadcastMs < THROTTLE_MS) return
            lastBroadcastMs = now
            val intent = Intent(context, ScheduleWidget::class.java).apply {
                action = ACTION_REFRESH
            }
            context.sendBroadcast(intent)
        }

        /** Пара с распарсенными границами (минуты от начала суток). */
        private data class Slot(val lesson: Lesson, val startMin: Int, val endMin: Int)

        /** Что показывать за дату: пары, особый статус (сессия/каникулы/…) или ничего. */
        private sealed interface DayView {
            data class Pairs(val slots: List<Slot>) : DayView
            data class Status(val title: String, val subtitle: String?) : DayView
            object Empty : DayView
        }

        /**
         * Сводит расписание и график учебного процесса к одному ответу.
         * Особые статусы (сессия/каникулы/практика/праздник/вне семестра)
         * важнее недельного шаблона: в эти дни пар нет, показываем статус.
         */
        private fun resolveDay(
            date: LocalDate, schedule: WeekSchedule,
            academicCal: AcademicCalendar?, weekType: WeekType
        ): DayView = when (val status = DayStatusResolver.resolve(date, academicCal)) {
            DayStatus.Weekend -> DayView.Empty
            is DayStatus.Holiday -> DayView.Status("Праздничный день", status.rangeText)
            is DayStatus.Vacation -> DayView.Status("Каникулы", status.rawTitle)
            is DayStatus.Internship -> DayView.Status("Практика", status.rawTitle)
            DayStatus.ExamSession -> DayView.Status("Экзаменационная сессия", null)
            DayStatus.NotInSemester -> DayView.Status("Семестр ещё не начался или уже закончился", null)
            DayStatus.Regular -> {
                val slots = slotsForDate(date, schedule, weekType)
                if (slots.isEmpty()) DayView.Empty else DayView.Pairs(slots)
            }
        }

        /** Отфильтрованные по типу недели пары конкретной даты, по времени. */
        private fun slotsForDate(date: LocalDate, schedule: WeekSchedule, weekType: WeekType): List<Slot> {
            val dayIndex = date.dayOfWeek.isoDayNumber - 1
            if (dayIndex > 5) return emptyList()   // воскресенье — расписания нет
            val daySchedule = schedule.days.find {
                it.dayOfWeek.lowercase().contains(DAY_NAMES[dayIndex])
            } ?: return emptyList()
            return daySchedule.lessons
                .filter { filterByWeek(it, weekType) }
                .mapNotNull { l -> parseTimeRange(l.time)?.let { Slot(l, it.first, it.second) } }
                .sortedBy { it.startMin }
        }

        private fun filterByWeek(lesson: Lesson, weekType: WeekType): Boolean = when (lesson.frequency) {
            Frequency.WEEKLY, Frequency.OTHER -> true
            Frequency.NUMERATOR, Frequency.NUMERATOR_MONTHLY ->
                weekType == WeekType.NUMERATOR || weekType == WeekType.UNKNOWN
            Frequency.DENOMINATOR, Frequency.DENOMINATOR_MONTHLY ->
                weekType == WeekType.DENOMINATOR || weekType == WeekType.UNKNOWN
        }

        private fun parseTimeRange(time: String): Pair<Int, Int>? {
            val parts = time.split("-", "–", "—").map { it.trim() }
            if (parts.size != 2) return null
            fun toMin(t: String): Int? {
                val hm = t.split(":")
                if (hm.size != 2) return null
                return (hm[0].trim().toIntOrNull() ?: return null) * 60 +
                    (hm[1].trim().toIntOrNull() ?: return null)
            }
            return (toMin(parts[0]) ?: return null) to (toMin(parts[1]) ?: return null)
        }

        private fun formatMin(totalMin: Int): String {
            val h = totalMin / 60
            val m = totalMin % 60
            return if (h > 0) "${h}ч ${m}м" else "${m}м"
        }

        /**
         * Одноразовый алярм на ближайший момент, когда содержимое виджета
         * должно поменяться: начало/конец пары, «час после последней пары»
         * (переключение на завтра), иначе — на полночь. Перевзводится на
         * каждый свой же выстрел (onReceive) и на onUpdate.
         *
         * Значение current/next и обратный отсчёт считаются в момент
         * рендера и «замерзают» до следующего триггера — RemoteViews сам
         * себя не перерисовывает. Поэтому ставим триггер ровно на границу,
         * а не полагаемся на updatePeriodMillis (батчится, плавает в Doze).
         */
        suspend fun scheduleNextRefresh(context: Context) {
            val tz = TimeZone.currentSystemDefault()
            val triggerMillis = runCatching { computeNextRefreshMillis(tz) }
                .getOrElse { nextMidnightMillis(tz) }
            armAlarm(context, triggerMillis)
        }

        private suspend fun computeNextRefreshMillis(tz: TimeZone): Long {
            val now = Clock.System.now().toLocalDateTime(tz)
            val today = now.date
            val currentMin = now.hour * 60 + now.minute

            val repo = AppDependencies.scheduleRepository
            val schedule = repo.getCachedSchedule()?.schedule ?: return nextMidnightMillis(tz)
            val weekCalendar = repo.getCachedWeekCalendar()
            val todayType = if (!weekCalendar.isNullOrEmpty())
                repo.getWeekTypeFromCalendar(today, weekCalendar) else repo.getCachedWeekType()
            val academicCal = AppDependencies.calendarRepository.getCachedCalendar()?.calendar

            // Особый день (сессия/каникулы/…) — границ пар нет, ждём полночь.
            val slots = when (val view = resolveDay(today, schedule, academicCal, todayType)) {
                is DayView.Pairs -> view.slots
                else -> return nextMidnightMillis(tz)
            }

            // Границы — все начала и концы пар строго после текущей минуты.
            val boundaries = slots.flatMap { listOf(it.startMin, it.endMin) }
                .filter { it > currentMin }
                .sorted()

            val minuteOfDay = boundaries.firstOrNull() ?: run {
                val lastEnd = slots.maxOfOrNull { it.endMin }
                if (lastEnd != null && currentMin < lastEnd + GRACE_MIN && lastEnd + GRACE_MIN < 24 * 60)
                    lastEnd + GRACE_MIN
                else return nextMidnightMillis(tz)
            }

            val trigger = LocalDateTime(
                today.year, today.monthNumber, today.dayOfMonth,
                minuteOfDay / 60, minuteOfDay % 60
            ).toInstant(tz).toEpochMilliseconds() + 5_000

            // Страховка от петли: триггер обязан быть в будущем.
            return if (trigger <= Clock.System.now().toEpochMilliseconds() + 1_000)
                nextMidnightMillis(tz) else trigger
        }

        private fun nextMidnightMillis(tz: TimeZone): Long {
            val now = Clock.System.now().toLocalDateTime(tz)
            val tomorrow = now.date.plus(1, DateTimeUnit.DAY)
            return LocalDateTime(tomorrow.year, tomorrow.monthNumber, tomorrow.dayOfMonth, 0, 1)
                .toInstant(tz).toEpochMilliseconds()
        }

        private fun armAlarm(context: Context, triggerMillis: Long) {
            val intent = Intent(context, ScheduleWidget::class.java).apply { action = ACTION_REFRESH }
            val pi = PendingIntent.getBroadcast(
                context, 9999, intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val alarm = context.getSystemService(Context.ALARM_SERVICE) as android.app.AlarmManager

            val canExact = android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.S ||
                alarm.canScheduleExactAlarms()
            try {
                if (canExact) {
                    alarm.setExactAndAllowWhileIdle(android.app.AlarmManager.RTC_WAKEUP, triggerMillis, pi)
                } else {
                    alarm.setAndAllowWhileIdle(android.app.AlarmManager.RTC_WAKEUP, triggerMillis, pi)
                }
            } catch (_: SecurityException) {
                runCatching {
                    alarm.setAndAllowWhileIdle(android.app.AlarmManager.RTC_WAKEUP, triggerMillis, pi)
                }
            }
        }
    }
}
