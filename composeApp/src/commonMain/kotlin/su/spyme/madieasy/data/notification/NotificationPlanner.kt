package su.spyme.madieasy.data.notification

import kotlinx.datetime.*
import su.spyme.madieasy.cancelAllNotifications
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
            now = Clock.System.now(), tz = TimeZone.currentSystemDefault(),
        )
        // План — неделя вперёд, обычно десятки напоминаний; потолок держит
        // диапазон id конечным, иначе лишние не снять.
        plan.take(MAX_PLANNED).forEachIndexed { i, n ->
            scheduleNotification(id = ID_BASE + i, title = n.title, body = n.body, triggerAtMillis = n.triggerAtMillis)
        }
    }
}
