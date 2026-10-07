package su.spyme.madieasy.ui.strings

import kotlinx.datetime.LocalDate
import su.spyme.madieasy.data.model.AcademicPeriod
import su.spyme.madieasy.data.model.ActivityType

/** «8 октября», с [withYear] — «8 октября 2026». */
fun Strings.dayMonth(date: LocalDate, withYear: Boolean = false): String {
    val text = "${date.dayOfMonth} ${monthsGenitive[date.monthNumber - 1]}"
    return if (withYear) "$text ${date.year}" else text
}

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
        .replace("{date}", dayMonth(date))
}
