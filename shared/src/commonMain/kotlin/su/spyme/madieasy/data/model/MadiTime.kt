package su.spyme.madieasy.data.model

import kotlinx.datetime.Clock
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.todayIn

/**
 * Пояс расписания МАДИ. «Сегодня», идущая пара, тип недели, напоминания и
 * виджет считаются по Москве, где бы ни был телефон: в поясе устройства у
 * студента во Владивостоке пара 09:00 «шла» бы в 02:00 по Москве. Время пар
 * на экранах показывается московским, как в самом расписании.
 */
val MadiTimeZone: TimeZone = TimeZone.of("Europe/Moscow")

/** Сегодняшняя дата по Москве. */
fun madiToday(): LocalDate = Clock.System.todayIn(MadiTimeZone)
