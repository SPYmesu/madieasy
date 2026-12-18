package su.spyme.madieasy.server.navigation

import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.isoDayNumber
import su.spyme.madieasy.data.model.Teacher
import su.spyme.madieasy.data.model.WeekType
import su.spyme.madieasy.data.model.lessonMinutes
import su.spyme.madieasy.data.model.lessonsOn
import su.spyme.madieasy.server.service.ScheduleSnapshot

/** Преподаватель из расписания: короткое имя («Фомин А.С.») и кабинет пары, которая идёт сейчас. */
class SchedulePerson(val name: String, val nowRoom: String? = null)

/** Преподаватели справочника МАДИ; у тех, у кого в [now] идёт пара по снимку расписаний, – её кабинет. */
fun schedulePeople(
    teachers: List<Teacher>,
    snapshot: ScheduleSnapshot?,
    weekType: WeekType,
    now: LocalDateTime,
): List<SchedulePerson> {
    val minute = now.hour * 60 + now.minute
    val roomByName = HashMap<String, String>()
    for (schedule in snapshot?.groups?.values.orEmpty()) {
        for (lesson in schedule.lessonsOn(now.date, weekType)) {
            val (start, end) = lessonMinutes(lesson.time) ?: continue
            if (minute !in start until end || lesson.room.isBlank()) continue
            for (name in lesson.teacher.split(',', ';').map { it.trim() }.filter { it.isNotEmpty() }) {
                roomByName.putIfAbsent(name, lesson.room)
            }
        }
    }
    return teachers.map { SchedulePerson(it.name, roomByName[it.name]) }
}
