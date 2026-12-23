package su.spyme.madieasy.data.notification

import kotlinx.coroutines.flow.first
import kotlinx.datetime.*
import su.spyme.madieasy.cancelAllNotifications
import su.spyme.madieasy.di.AppDependencies
import su.spyme.madieasy.data.model.*
import su.spyme.madieasy.scheduleNotification

object NotificationPlanner {

    /** Напоминания получают id `ID_BASE..ID_BASE + MAX_PLANNED - 1` — по ним их и снимают. */
    const val ID_BASE = 1000
    const val MAX_PLANNED = 100

    /** Снимает старые уведомления и ставит новые по [planNotifications]. */
    fun reschedule(
        schedule: WeekSchedule?,
        weekType: WeekType,
        weekCalendar: List<WeekCalendarEntry>,
        calendar: AcademicCalendar?,
        settings: NotificationSettings,
        group: Group?
    ) {
        cancelAllNotifications()
        if (schedule == null || group == null) return
        val plan = planNotifications(
            schedule, weekType, weekCalendar, calendar, settings,
            now = Clock.System.now(), tz = MadiTimeZone,
        )
        // План — неделя вперёд, обычно десятки напоминаний; потолок держит
        // диапазон id конечным, иначе лишние не снять.
        plan.take(MAX_PLANNED).forEachIndexed { i, n ->
            scheduleNotification(id = ID_BASE + i, title = n.title, body = n.body, triggerAtMillis = n.triggerAtMillis)
        }
    }

    /**
     * План по кэшу приложения, без сети и без ViewModel: будильники стираются
     * перезагрузкой телефона, а приложение могут не открывать днями.
     */
    suspend fun rescheduleFromCache() {
        val repo = AppDependencies.scheduleRepository
        val group = repo.getSelectedGroup()
        val schedule = repo.getCachedSchedule()?.takeIf { it.isOf(group) }?.schedule
        val weekCalendar = repo.getCachedWeekCalendar().orEmpty()
        val today = madiToday()
        // Календарь может не покрывать сегодня: с неизвестным типом пришли бы пары обеих недель.
        val weekType = repo.getWeekTypeFromCalendar(today, weekCalendar).takeIf { it != WeekType.UNKNOWN }
            ?: repo.getCachedWeekTypeFor(today)
        reschedule(
            schedule, weekType, weekCalendar,
            AppDependencies.calendarRepository.getCachedCalendar()?.calendar,
            AppDependencies.settingsRepository.notificationSettingsFlow.first(),
            group,
        )
    }
}
