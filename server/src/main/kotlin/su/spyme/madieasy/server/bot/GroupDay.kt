package su.spyme.madieasy.server.bot

import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import su.spyme.madieasy.data.model.DayStatus
import su.spyme.madieasy.data.model.DayStatusResolver
import su.spyme.madieasy.data.model.ExamScheduleState
import su.spyme.madieasy.data.model.Group
import su.spyme.madieasy.data.model.allDayOn
import su.spyme.madieasy.data.model.lessonsOn
import su.spyme.madieasy.data.model.normalizeRoom
import su.spyme.madieasy.data.model.searchMatches
import su.spyme.madieasy.data.model.weekTypeForDate
import su.spyme.madieasy.server.rollcall.GroupRef
import su.spyme.madieasy.server.rollcall.LessonRef
import su.spyme.madieasy.server.service.MadiService
import su.spyme.madieasy.server.webapp.ZaochPages
import su.spyme.madieasy.server.webapp.zaochStartParam

/**
 * День группы: сообщение Telegram, есть ли занятия и ссылка на него в приложении.
 * [certain] `false` – график не загрузился, и день показан обычным, хотя может быть праздником.
 */
class GroupDay(val html: String, val busy: Boolean, val lessons: List<LessonRef>, val startParam: String, val certain: Boolean = true)

/** Группы и их дни для команд бота – очные из МАДИ, заочные из статики скрапера. */
class GroupSchedules(private val madi: MadiService, private val zaoch: () -> ZaochPages) {

    /**
     * Группы под [query]: точное имя (регистр, пробелы и раскладка не важны) – одна, иначе все похожие.
     * МАДИ недоступен и списка нет в кэше – исключение.
     */
    suspend fun find(query: String): List<GroupRef> {
        val all = madi.getGroups().map { GroupRef(it.name, it.id) } + zaoch().groups.keys.map { GroupRef(it) }
        val similar = all.filter { searchMatches(it.name, query) }
        // Подходящее имя той же длины, что запрос, – это он и есть, только в другой раскладке.
        val exact = similar.filter { normalizeRoom(it.name).length == query.count { c -> !c.isWhitespace() && c != '.' && c != '-' } }
        return exact.ifEmpty { similar }.distinctBy { it.name }
    }

    /** `null` – группы больше нет или расписание сейчас не загрузить. */
    suspend fun day(ref: GroupRef, date: LocalDate, today: LocalDate): GroupDay? {
        if (ref.id == null) {
            val lessons = zaoch().groups[ref.name] ?: return null
            val day = lessons.filter { it.date == date }.map { LessonRef(date, it.time, it.subject) }
            return GroupDay(formatZaochMessage(ref.name, date, lessons), day.isNotEmpty(), day, datedStartParam(date, zaochStartParam(ref.name)))
        }
        val group: Group = runCatching { madi.currentGroup(ref.id, ref.name) }.getOrNull() ?: return null
        // Разом: МАДИ бывает отвечает по полминуты на запрос.
        val (schedule, calendar, weekCalendar) = coroutineScope {
            val s = async { runCatching { madi.getSchedule(group) }.getOrNull() }
            val c = async { runCatching { madi.getGroupCalendar(group.name) } }
            val w = async { runCatching { madi.getWeekCalendar() }.getOrDefault(emptyList()) }
            Triple(s.await(), c.await(), w.await())
        }
        val status = DayStatusResolver.resolve(date, calendar.getOrNull())
        val exams = if (status == DayStatus.ExamSession) runCatching { madi.getExamSchedule(group) }.getOrNull() else null
        val weekType = weekTypeForDate(today, date, madi.weekTypeOrFallback(), weekCalendar)
        if (schedule == null && status != DayStatus.ExamSession) return null

        val lessons = when {
            date.dayOfWeek == DayOfWeek.SUNDAY -> emptyList()
            status == DayStatus.ExamSession -> (exams as? ExamScheduleState.Ready)?.exams.orEmpty()
                .filter { it.date == date }.map { LessonRef(date, it.dateTime.time.toString(), it.subject) }
            status == DayStatus.Regular -> schedule?.lessonsOn(date, weekType).orEmpty().map { LessonRef(date, it.time, it.subject) }
            else -> emptyList()
        }
        val allDay = status == DayStatus.Regular && schedule?.allDayOn(date, weekType).orEmpty().isNotEmpty()
        return GroupDay(
            formatScheduleMessage(group, date, weekType, schedule, status, exams),
            lessons.isNotEmpty() || allDay, lessons, datedStartParam(date, "group-${group.id}"),
            certain = calendar.isSuccess && (status != DayStatus.ExamSession || exams != null),
        )
    }
}
