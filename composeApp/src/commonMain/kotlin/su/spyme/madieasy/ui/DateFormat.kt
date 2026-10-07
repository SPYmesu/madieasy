package su.spyme.madieasy.ui

import kotlinx.datetime.LocalDate

/** «08.10.2026». */
internal fun formatDate(date: LocalDate): String =
    "${date.dayOfMonth.toString().padStart(2, '0')}.${date.monthNumber.toString().padStart(2, '0')}.${date.year}"

/** «09:05». */
internal fun formatTime(hour: Int, minute: Int): String =
    "${hour.toString().padStart(2, '0')}:${minute.toString().padStart(2, '0')}"
