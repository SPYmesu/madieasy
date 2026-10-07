package su.spyme.madieasy.data.notification

import kotlinx.datetime.*
import su.spyme.madieasy.cancelAllNotifications
import su.spyme.madieasy.data.model.*
import su.spyme.madieasy.scheduleNotification

object NotificationPlanner {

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
            now = Clock.System.now(), tz = TimeZone.currentSystemDefault(),
        )
        plan.forEachIndexed { i, n ->
            scheduleNotification(id = 1000 + i, title = n.title, body = n.body, triggerAtMillis = n.triggerAtMillis)
        }
    }
}
