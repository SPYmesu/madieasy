package su.spyme.madieasy.data.model

import kotlinx.serialization.Serializable

@Serializable
data class Teacher(val id: Int, val name: String)

@Serializable
data class TeacherLesson(
    val time: String,
    val groups: List<String>,
    val subject: String,
    val type: LessonType,
    val frequency: Frequency,
    val room: String
)

@Serializable
data class TeacherDaySchedule(
    val dayOfWeek: String,
    val lessons: List<TeacherLesson>
)

@Serializable
data class TeacherSchedule(
    val days: List<TeacherDaySchedule>
)

/**
 * Учебный год и семестр, за которые МАДИ отдаёт расписание преподавателя.
 * `yearId` — как в `tp_year` (26 → 2026/27), `semNo` — 1 осенний, 2 весенний.
 * Берётся из формы выбора преподавателя: сайт сам помечает текущие.
 */
@Serializable
data class AcademicTerm(val yearId: Int, val semNo: Int)
