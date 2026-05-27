package su.spyme.madieasy.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import su.spyme.madieasy.MainActivity
import su.spyme.madieasy.R
import su.spyme.madieasy.di.AppDependencies
import su.spyme.madieasy.data.model.Frequency
import su.spyme.madieasy.data.model.Lesson
import su.spyme.madieasy.data.model.WeekType
import kotlinx.datetime.*

class ScheduleWidget : AppWidgetProvider() {

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        val pendingResult = goAsync()
        scope.launch {
            try {
                ids.forEach { id -> updateWidget(context, manager, id) }
                runCatching { scheduleMidnightRefresh(context) }
                reportWidgetUpdate(trigger = "onUpdate", outcome = "ok", count = ids.size)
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
                    reportWidgetUpdate(trigger = "manual", outcome = "ok", count = ids.size)
                } finally {
                    pendingResult.finish()
                }
            }
        }
    }

    private fun reportWidgetUpdate(trigger: String, outcome: String, count: Int) {
        runCatching {
            su.spyme.madieasy.di.AppDependencies.analytics.event(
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
            val group = AppDependencies.scheduleRepository.getSelectedGroup()
            val schedule = AppDependencies.scheduleRepository.getCachedSchedule()?.schedule

            val weekCalendar = AppDependencies.scheduleRepository.getCachedWeekCalendar()
            val now = Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault())
            val today = now.date

            val weekType = if (!weekCalendar.isNullOrEmpty()) {
                AppDependencies.scheduleRepository.getWeekTypeFromCalendar(today, weekCalendar)
            } else {
                AppDependencies.scheduleRepository.getCachedWeekType()
            }

            views.setTextViewText(R.id.widget_group, group?.name ?: "MadiEasy")
            views.setTextViewText(
                R.id.widget_week_type,
                when (weekType) {
                    WeekType.NUMERATOR -> "Числ."
                    WeekType.DENOMINATOR -> "Знам."
                    WeekType.UNKNOWN -> ""
                }
            )

            if (schedule == null) {
                setEmpty(views, "Откройте приложение")
                manager.updateAppWidget(widgetId, views)
                return
            }

            val dayIndex = now.dayOfWeek.isoDayNumber - 1
            val currentMin = now.hour * 60 + now.minute
            val dayNames = listOf("понедельник", "вторник", "среда", "четверг", "пятница", "суббота")

            if (dayIndex > 5) {
                setEmpty(views, "Выходной")
                manager.updateAppWidget(widgetId, views)
                return
            }

            val daySchedule = schedule.days.find {
                it.dayOfWeek.lowercase().contains(dayNames[dayIndex])
            }

            val filtered = daySchedule?.lessons?.filter { filterByWeek(it, weekType) }.orEmpty()

            if (filtered.isEmpty()) {
                setEmpty(views, "Нет пар сегодня")
                manager.updateAppWidget(widgetId, views)
                return
            }

            var currentLesson: Lesson? = null
            var nextLesson: Lesson? = null

            for (lesson in filtered) {
                val range = parseTimeRange(lesson.time) ?: continue
                when {
                    currentMin in range.first..range.second -> {
                        currentLesson = lesson; break
                    }
                    range.first > currentMin && nextLesson == null -> {
                        nextLesson = lesson
                    }
                }
            }

            val displayLesson = currentLesson ?: nextLesson
            if (displayLesson == null) {
                setEmpty(views, "Пары закончились")
                manager.updateAppWidget(widgetId, views)
                return
            }

            val range = parseTimeRange(displayLesson.time)

            val countdown = if (currentLesson != null && range != null) {
                val remaining = range.second - currentMin
                "осталось ${formatMin(remaining)}"
            } else if (nextLesson != null && range != null) {
                val until = range.first - currentMin
                "через ${formatMin(until)}"
            } else ""

            views.setTextViewText(R.id.widget_time, displayLesson.time)
            views.setTextViewText(R.id.widget_countdown, countdown)
            views.setTextViewText(R.id.widget_subject, displayLesson.subject)
            views.setTextViewText(R.id.widget_room, displayLesson.room)
            views.setTextViewText(
                R.id.widget_teacher,
                displayLesson.teacher.replace(Regex("\\s+"), " ")
            )

        } catch (_: Exception) {
            views.setTextViewText(R.id.widget_group, "MadiEasy")
            setEmpty(views, "Ошибка загрузки")
        }

        manager.updateAppWidget(widgetId, views)
    }

    private fun setEmpty(views: RemoteViews, msg: String) {
        views.setTextViewText(R.id.widget_subject, msg)
        views.setTextViewText(R.id.widget_time, "")
        views.setTextViewText(R.id.widget_countdown, "")
        views.setTextViewText(R.id.widget_room, "")
        views.setTextViewText(R.id.widget_teacher, "")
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

    companion object {
        const val ACTION_REFRESH = "su.spyme.madieasy.WIDGET_REFRESH"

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

        fun scheduleMidnightRefresh(context: Context) {
            val intent = Intent(context, ScheduleWidget::class.java).apply {
                action = ACTION_REFRESH
            }
            val pi = PendingIntent.getBroadcast(
                context, 9999, intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val alarm = context.getSystemService(Context.ALARM_SERVICE) as android.app.AlarmManager

            val now = Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault())
            val tomorrow = now.date.plus(1, DateTimeUnit.DAY)
            val midnight = LocalDateTime(tomorrow.year, tomorrow.monthNumber, tomorrow.dayOfMonth, 0, 1)
            val triggerMillis = midnight.toInstant(TimeZone.currentSystemDefault()).toEpochMilliseconds()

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
