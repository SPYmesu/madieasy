package su.spyme.madieasy.server.bot

import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.datetime.Clock
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.plus
import kotlinx.datetime.toLocalDateTime
import su.spyme.madieasy.data.model.AcademicCalendar
import su.spyme.madieasy.data.model.DayStatus
import su.spyme.madieasy.data.model.DayStatusResolver
import su.spyme.madieasy.data.model.ExamScheduleState
import su.spyme.madieasy.data.model.Group
import su.spyme.madieasy.data.model.LessonType
import su.spyme.madieasy.data.model.WeekCalendarEntry
import su.spyme.madieasy.data.model.WeekSchedule
import su.spyme.madieasy.data.model.WeekType
import su.spyme.madieasy.data.model.ZaochLesson
import su.spyme.madieasy.data.model.allDayOn
import su.spyme.madieasy.data.model.lessonsOn
import su.spyme.madieasy.data.model.normalizeRoom
import su.spyme.madieasy.data.model.searchMatches
import su.spyme.madieasy.data.model.weekTypeForDate
import su.spyme.madieasy.server.rollcall.GroupRef
import su.spyme.madieasy.server.rollcall.LessonRef
import su.spyme.madieasy.server.service.MadiService
import su.spyme.madieasy.server.service.savedAt
import su.spyme.madieasy.server.service.ScheduleSnapshot
import su.spyme.madieasy.server.webapp.ZaochPages
import su.spyme.madieasy.server.webapp.zaochStartParam
import su.spyme.madieasy.ui.strings.dayMonth
import su.spyme.madieasy.ui.strings.stringsRu

/** Занятие в определённый день: пара, экзамен или занятие заочников (у них вид неизвестен – [LessonType.OTHER]). */
data class DayLesson(
    val date: LocalDate,
    val time: String,
    val subject: String,
    val type: LessonType,
    val teacher: String,
    val room: String,
)

/**
 * День группы: сообщение Telegram, занятия и ссылка на него в приложении.
 * [certain] `false` – не загрузился график (день показан обычным, хотя может быть праздником) или экзамены в сессию.
 */
class GroupDay(
    val date: LocalDate,
    val html: String,
    val status: DayStatus,
    val items: List<DayLesson>,
    /** Занятия на весь день без времени: «День самостоятельной работы». */
    val allDay: List<String>,
    val startParam: String,
    val certain: Boolean = true,
    /** Идёт сессия, а есть ли в этот день экзамен, неизвестно – почему. */
    val examsUnknown: String? = null,
) {
    val busy: Boolean get() = items.isNotEmpty() || allDay.isNotEmpty()
    val lessons: List<LessonRef> get() = items.map { LessonRef(it.date, it.time, it.subject) }
}

/** Расписание одной группы, загруженное один раз: дни из него берутся без новых запросов к МАДИ. */
abstract class Timetable(val group: GroupRef) {
    /** Занятия без привязки к дате – по ним узнаём предметы и преподавателей группы. */
    abstract val lessons: List<DayLesson>

    /** `false` – расписания пар нет ни у МАДИ, ни в снимке: говорить «пар нет» нельзя. */
    open val loaded: Boolean = true

    /** МАДИ не отвечает, а расписание сохранено тогда; null – свежее. */
    open val savedAt: Instant? = null
    open val calendar: AcademicCalendar? = null

    /** `false` – график не загрузился: праздники, каникулы и сессия показаны обычными днями. */
    open val certain: Boolean = true

    /** `null` – этот день сейчас не показать. */
    abstract suspend fun day(date: LocalDate): GroupDay?
    abstract fun weekType(date: LocalDate): WeekType

    /** Дни, где могут быть занятия, по порядку от [from]. */
    abstract fun ahead(from: LocalDate): List<LocalDate>

    /** Экзамены: null – не загрузились или МАДИ их ещё не выложил, с какого числа выложит – [examsFrom]. */
    abstract suspend fun exams(): List<DayLesson>?
    open suspend fun examsFrom(): LocalDate? = null

    /** `false` – расписание экзаменов сейчас не загрузилось (а не «ещё не выложено»). */
    open suspend fun examsLoaded(): Boolean = true
}

/** Пометка под расписанием, которое показываем вместо свежего. */
internal fun savedNote(savedAt: Instant): String {
    val at = savedAt.toLocalDateTime(MOSCOW_TZ)
    return "Сайт МАДИ сейчас не отвечает, это расписание сохранено ${stringsRu().dayMonth(at.date)} в %02d:%02d.".format(at.hour, at.minute)
}

/** Дальше сессии с каникулами искать ближайшую пару незачем. */
private const val AHEAD_DAYS = 60

/** Группы и их дни для бота – очные из МАДИ, заочные из статики скрапера. */
class GroupSchedules(
    private val madi: MadiService,
    /** Ночной снимок расписаний: из него отвечаем, когда МАДИ лежит, а группу здесь ещё не спрашивали. */
    private val snapshot: () -> ScheduleSnapshot? = { null },
    private val now: () -> Instant = { Clock.System.now() },
    private val zaoch: () -> ZaochPages,
) {
    /** Все группы. МАДИ недоступен, а списка нет ни в кэше, ни в снимке – исключение. */
    suspend fun all(): List<GroupRef> {
        val groups = runCatching { madi.getGroups() }.getOrElse { e -> snapshot()?.groups?.keys ?: throw e }
        return groups.map { GroupRef(it.name, it.id) } + zaoch().groups.keys.map { GroupRef(it) }
    }

    /** Заочные занятия по группам. */
    fun extramural(): Map<String, List<ZaochLesson>> = runCatching { zaoch().groups }.getOrDefault(emptyMap())

    /** Группы под [query]: точное имя (регистр, пробелы и раскладка не важны) – одна, иначе все похожие. */
    suspend fun find(query: String): List<GroupRef> {
        val similar = all().filter { searchMatches(it.name, query) }
        // Подходящее имя той же длины, что запрос, – это он и есть, только в другой раскладке.
        val exact = similar.filter { normalizeRoom(it.name).length == query.count { c -> !c.isWhitespace() && c != '.' && c != '-' } }
        return exact.ifEmpty { similar }.distinctBy { it.name }
    }

    /** `null` – группы больше нет или расписание сейчас не загрузить. */
    suspend fun day(ref: GroupRef, date: LocalDate, today: LocalDate): GroupDay? {
        val table = load(ref, today) ?: return null
        val day = table.day(date) ?: return null
        val saved = table.savedAt ?: return day
        return GroupDay(day.date, "${day.html}<p><i>${savedNote(saved)}</i></p>", day.status, day.items, day.allDay, day.startParam, day.certain, day.examsUnknown)
    }

    /** `null` – группы больше нет или расписание не загрузить и в снимке её нет. */
    suspend fun load(ref: GroupRef, today: LocalDate): Timetable? {
        if (ref.id == null) return zaoch().groups[ref.name]?.let { Extramural(ref, it, today) }
        val found = runCatching { madi.currentGroup(ref.id, ref.name) }
        val group = if (found.isSuccess) found.getOrNull() ?: return null
        else snapshot()?.groups?.keys?.firstOrNull { it.name == ref.name } ?: return null
        // Разом: МАДИ бывает отвечает по полминуты на запрос.
        val (loaded, calendar, weekCalendar) = coroutineScope {
            val s = async { runCatching { madi.getCachedSchedule(group) }.getOrNull() }
            val c = async { runCatching { madi.getGroupCalendar(group.name) } }
            val w = async { runCatching { madi.getWeekCalendar() }.getOrDefault(emptyList()) }
            Triple(s.await(), c.await(), w.await())
        }
        // Пустое и не подтверждённое – страница техработ, а не «пар нет»: настоящее расписание пустым не бывает.
        // Старому без даты верить нельзя, снимок хотя бы датирован.
        val live = loaded?.takeIf { !it.undated && (it.value.days.isNotEmpty() || madi.isScheduleRemoved(group)) }
        val night = if (live == null) snapshot() else null
        val schedule = live?.value ?: night?.groups?.get(group)?.takeIf { it.days.isNotEmpty() }
        return FullTime(
            group, schedule,
            // Снимок – всегда замена несостоявшемуся ответу МАДИ.
            savedAt = if (live != null) live.savedAt(now()) else night?.builtAt?.takeIf { schedule != null },
            calendar.getOrNull(), calendar.isSuccess, today, madi.weekTypeOrFallback(), weekCalendar,
        )
    }

    private inner class FullTime(
        private val madiGroup: Group,
        private val schedule: WeekSchedule?,
        override val savedAt: Instant?,
        override val calendar: AcademicCalendar?,
        override val certain: Boolean,
        private val today: LocalDate,
        private val currentWeek: WeekType,
        private val weekCalendar: List<WeekCalendarEntry>,
    ) : Timetable(GroupRef(madiGroup.name, madiGroup.id)) {

        override val loaded get() = schedule != null

        override val lessons = schedule?.days.orEmpty().flatMap { d ->
            d.lessons.map { DayLesson(today, it.time, it.subject, it.type, it.teacher, it.room) }
        }

        override fun ahead(from: LocalDate) = (0..AHEAD_DAYS).map { from.plus(it, DateTimeUnit.DAY) }

        override fun weekType(date: LocalDate) = weekTypeForDate(today, date, currentWeek, weekCalendar)

        // Кэш MadiService держит экзамены полчаса, своя копия не нужна.
        private suspend fun examState() = runCatching { madi.getExamSchedule(madiGroup) }.getOrNull()

        override suspend fun exams() = (examState() as? ExamScheduleState.Ready)?.lessons()

        override suspend fun examsLoaded() = examState() != null

        override suspend fun examsFrom() = (examState() as? ExamScheduleState.NotYet)?.availableFrom

        private fun ExamScheduleState.Ready.lessons() = exams.sortedBy { it.dateTime }
            .map { DayLesson(it.date, it.dateTime.time.toString(), it.subject, LessonType.EXAM, it.teacher, it.room) }

        override suspend fun day(date: LocalDate): GroupDay? {
            val status = DayStatusResolver.resolve(date, calendar)
            val exams = if (status == DayStatus.ExamSession) examState() else null
            if (schedule == null && status != DayStatus.ExamSession) return null
            val weekType = weekType(date)
            val items = when {
                date.dayOfWeek == DayOfWeek.SUNDAY -> emptyList()
                status == DayStatus.ExamSession -> (exams as? ExamScheduleState.Ready)?.lessons().orEmpty().filter { it.date == date }
                status == DayStatus.Regular -> schedule?.lessonsOn(date, weekType).orEmpty()
                    .map { DayLesson(date, it.time, it.subject, it.type, it.teacher, it.room) }
                else -> emptyList()
            }
            val allDay = if (status == DayStatus.Regular) schedule?.allDayOn(date, weekType).orEmpty().map { it.title } else emptyList()
            return GroupDay(
                date, formatScheduleMessage(madiGroup, date, weekType, schedule, status, exams), status,
                items, allDay, datedStartParam(date, "group-${madiGroup.id}"),
                certain && (status != DayStatus.ExamSession || exams != null),
                examsUnknown = if (status != DayStatus.ExamSession || exams is ExamScheduleState.Ready) null
                else if (exams == null) "расписание экзаменов сейчас не загружается" else "расписания экзаменов ещё нет",
            )
        }
    }

    private inner class Extramural(ref: GroupRef, private val dated: List<ZaochLesson>, private val today: LocalDate) : Timetable(ref) {
        override val lessons = dated.sortedWith(compareBy({ it.date }, { it.time })).map {
            DayLesson(it.date, it.time, it.subject, if (it.isExam) LessonType.EXAM else LessonType.OTHER, it.who, it.room)
        }

        override suspend fun day(date: LocalDate) = GroupDay(
            date, formatZaochMessage(group.name, date, dated), if (date.dayOfWeek == DayOfWeek.SUNDAY) DayStatus.Weekend else DayStatus.Regular,
            lessons.filter { it.date == date }, emptyList(), datedStartParam(date, zaochStartParam(group.name)),
        )

        override fun ahead(from: LocalDate) = lessons.map { it.date }.filter { it >= from }.distinct()

        // Числитель и знаменатель у заочников не важны: занятия идут по датам.
        override fun weekType(date: LocalDate) = WeekType.UNKNOWN

        override suspend fun exams() = lessons.filter { it.type == LessonType.EXAM && it.date >= today }
    }
}
