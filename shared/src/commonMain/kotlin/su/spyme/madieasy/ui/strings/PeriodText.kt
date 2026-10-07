package su.spyme.madieasy.ui.strings

import su.spyme.madieasy.data.model.AcademicPeriod
import su.spyme.madieasy.data.model.ActivityType

/** «Сейчас занятия, до 29 декабря» / «Дальше сессия с 30 декабря». Зеркало — periodText в webapp/js/dateutil.js. */
fun Strings.periodText(period: AcademicPeriod): String {
    val what = text(
        when (period.activity.type) {
            ActivityType.THEORY -> "periodTheory"
            ActivityType.EXAM_SESSION -> "periodSession"
            ActivityType.VACATION -> "periodVacation"
            else -> "periodInternship"
        }
    )
    val date = if (period.isNow) period.activity.end ?: period.activity.start else period.activity.start
    return text(if (period.isNow) "periodNow" else "periodNext")
        .replace("{what}", what)
        .replace("{date}", "${date.dayOfMonth} ${monthsGenitive[date.monthNumber - 1]}")
}
