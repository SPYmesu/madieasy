package su.spyme.madieasy.server.assistant

import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.daysUntil
import kotlinx.datetime.isoDayNumber
import kotlinx.datetime.plus
import kotlinx.datetime.toLocalDateTime
import su.spyme.madieasy.data.model.ActivityType
import su.spyme.madieasy.data.model.DayStatus
import su.spyme.madieasy.data.model.DayStatusResolver
import su.spyme.madieasy.data.model.ExamScheduleState
import su.spyme.madieasy.data.model.LessonType
import su.spyme.madieasy.data.model.ScheduleSubject
import su.spyme.madieasy.data.model.Teacher
import su.spyme.madieasy.data.model.WEEKDAY_NAMES
import su.spyme.madieasy.data.model.WeekType
import su.spyme.madieasy.data.model.examSession
import su.spyme.madieasy.data.model.latinToCyrillic
import su.spyme.madieasy.data.model.lessonMinutes
import su.spyme.madieasy.data.model.matchTeachers
import su.spyme.madieasy.data.model.mergeTeachers
import su.spyme.madieasy.data.model.normalizeRoom
import su.spyme.madieasy.data.model.normalizeTeacherKey
import su.spyme.madieasy.data.model.occursIn
import su.spyme.madieasy.data.model.weekTypeForDate
import su.spyme.madieasy.server.bot.DayLesson
import su.spyme.madieasy.server.bot.GroupDay
import su.spyme.madieasy.server.bot.GroupSchedules
import su.spyme.madieasy.server.bot.Timetable
import su.spyme.madieasy.server.bot.escape
import su.spyme.madieasy.server.bot.savedNote
import su.spyme.madieasy.server.kb.KbEntry
import su.spyme.madieasy.server.kb.KnowledgeService
import su.spyme.madieasy.server.rollcall.GroupRef
import su.spyme.madieasy.server.service.MadiService
import su.spyme.madieasy.server.service.ScheduleSnapshot
import su.spyme.madieasy.server.service.savedAt
import su.spyme.madieasy.server.webapp.SITE_URL
import su.spyme.madieasy.ui.strings.dayMonth
import su.spyme.madieasy.ui.strings.stringsRu

private val RU = stringsRu()
private val MOSCOW = TimeZone.of("Europe/Moscow")
private val ON_WEEKDAY = listOf("в понедельник", "во вторник", "в среду", "в четверг", "в пятницу", "в субботу", "в воскресенье")

/** Звонки МАДИ, если их не вывести из расписаний. */
private val USUAL_BELLS = listOf(
    "08:15 - 09:45", "09:55 - 11:25", "11:35 - 13:05", "13:55 - 15:25", "15:35 - 17:05", "17:15 - 18:45", "18:50 - 20:20", "20:30 - 22:00",
)

/** Разрыв между парами длиннее часа – окно; обычный обеденный перерыв короче. */
private const val WINDOW_MINUTES = 60

/** Ответы на понятые вопросы ([Meaning]). */
internal class Answers(
    private val schedules: GroupSchedules,
    private val madi: MadiService,
    private val weather: Weather,
    private val snapshot: () -> ScheduleSnapshot?,
    private val clock: () -> Instant,
) {
    /** Один ответ: «сейчас» в нём не меняется. */
    private inner class Now {
        val instant = clock()
        val local: LocalDateTime = instant.toLocalDateTime(MOSCOW)
        val today: LocalDate = local.date
        val minute = local.time.hour * 60 + local.time.minute

        /** Понедельник недели, о которой спросили. В воскресенье «неделя» – уже следующая. */
        fun week(m: Meaning): LocalDate = monday(m.date ?: if (today.dayOfWeek.isoDayNumber == 7) today.plus(1, DateTimeUnit.DAY) else today)
    }

    suspend fun answer(m: Meaning, group: GroupRef?, groupHint: String, dialog: Dialog?, text: String): Reply {
        val now = Now()
        val base = Dialog(now.instant, m.intent!!, if (m.week) now.week(m) else m.date, m.subject, m.type, m.teacher, m.group, m.pair, week = m.week)
        when (m.intent) {
            Intent.WEEK_TYPE -> return weekType(m, now, base)
            Intent.BELLS -> return Reply(bells().withIndex().joinToString("\n", "<b>Звонки</b>\n") { (i, b) -> "${i + 1} пара: ${dash(b)}" }, base)
            Intent.WEATHER -> return weather(m, now, base)
            Intent.HELP -> return Reply(HELP, dialog, options = listOf(Intent.DAY, Intent.NEXT, Intent.WEEK).map { Option(it.example.replaceFirstChar(Char::uppercase), it.example) })
            Intent.TEACHER -> if (m.teacher != null) return teacher(m, group, now, base)
            else return Reply("Напишите фамилию преподавателя, например: <i>где Иванов в среду</i>.", dialog)
            else -> Unit
        }
        m.unknownGroup?.let { return unknownGroup(it, m.date, text, dialog) }
        if (group == null) return Reply("Не знаю вашу группу. $groupHint", dialog, needsGroup = true)
        val notLoaded = Reply("Расписание группы ${escape(group.name)} сейчас не загружается, попробуйте позже.", dialog)
        val table = schedules.load(group, now.today) ?: return notLoaded
        // Без расписания пар остаются график и экзамены: в сессию день из них и состоит.
        if (!table.loaded && m.intent !in setOf(Intent.VACATION, Intent.EXAMS)) {
            val byLessons = m.unknownSubject != null || m.intent in setOf(Intent.SUBJECTS, Intent.WHEN, Intent.TEACHER_OF)
            if (byLessons || table.day(m.date ?: now.today) == null) return notLoaded
        }
        if ((m.unknownSubject != null && m.intent != Intent.EXAMS) || (m.subject == null && m.intent == Intent.WHEN && m.type == null)) return noSubject(m.unknownSubject, table, dialog)
        val r = Schedule(table, m, now, base).reply()
        var html = r.html
        // Без графика все дни выглядят учебными. Страницу техработ не отличить от «графика нет», поэтому
        // предупреждаем в обоих случаях; у заочников занятия по датам, график им не нужен.
        if (table.group.id != null && table.calendar == null && m.intent !in ANY_DAY) html = withNote(html, r.rich, UNCERTAIN)
        table.savedAt?.let { html = withSaved(html, r.rich, it) }
        return Reply(html, r.dialog, r.rich, r.startParam, r.options, notFound = r.notFound)
    }

    private fun withSaved(html: String, rich: Boolean, saved: Instant): String {
        return withNote(html, rich, savedNote(saved))
    }

    private fun withNote(html: String, rich: Boolean, note: String) = if (rich) "$html<p><i>$note</i></p>" else "$html\n\n<i>$note</i>"

    /** [text] – сам вопрос: кнопка повторяет его с точным именем группы, не теряя ни дня, ни сути. */
    private suspend fun unknownGroup(name: String, date: LocalDate?, text: String, dialog: Dialog?): Reply {
        fun again(group: String): String {
            val parts = text.trim().split(Regex("\\s+"))
            val i = parts.indexOfFirst { p -> listOf(p, latinToCyrillic(p)).any { normalizeRoom(it).trim('?', '!', ',', ';', ':') == name } }
            val same = if (i < 0) null else parts.toMutableList().also { it[i] = group }.joinToString(" ")
            // Кнопка вмещает немного: длинный вопрос сокращаем до расписания на тот же день.
            return same?.takeIf { it.toByteArray().size <= MAX_OPTION } ?: ("расписание $group" + date?.let { " ${it.dayOfMonth}.${it.monthNumber}.${it.year}" }.orEmpty())
        }
        val found = runCatching { schedules.find(name) }.getOrNull() ?: return Reply("Список групп сейчас не загружается, попробуйте позже.", dialog)
        return if (found.isEmpty()) Reply("Группы «${escape(name)}» в расписании нет, проверьте название.", dialog, notFound = true)
        else Reply("Какая именно группа?", dialog, options = found.take(6).map { Option(it.name, again(it.name)) })
    }

    private fun noSubject(word: String?, table: Timetable, dialog: Dialog?): Reply {
        val subjects = table.lessons.map { it.subject }.distinct().sorted()
        val head = if (word == null) "Не понял, о каком предмете вопрос." else "Предмета «${escape(word)}» в расписании ${escape(table.group.name)} нет."
        return Reply(head + if (subjects.isEmpty()) "" else "\n\nЕсть: " + subjects.joinToString(", ") { escape(it) } + ".", dialog, notFound = true)
    }

    // ---- Расписание группы ----

    private inner class Schedule(private val table: Timetable, private val m: Meaning, private val now: Now, private val base: Dialog) {

        private val name = escape(table.group.name)

        /** Пара, о которой ответ: «а где?» и «а кто ведёт?» – про неё. */
        private var shown: Shown? = null

        private fun weekDates(): List<LocalDate> = now.week(m).let { from -> (0..6).map { from.plus(it, DateTimeUnit.DAY) } }

        /** Ответ за неделю: по строке на день с парами. */
        private suspend fun byDay(title: String, text: (GroupDay) -> String?): Reply {
            val days = weekDates().map { table.day(it) ?: return notLoaded() }
            val rows = days.filter { it.items.isNotEmpty() }
                .mapNotNull { day -> text(day)?.let { "${shortDay(day.date)}: $it" } }
            val dates = weekDates().let { "${RU.dayMonth(it.first())} – ${RU.dayMonth(it.last())}" }
            val session = days.firstNotNullOfOrNull(::session)
            return Reply("<b>$title</b>, $dates\n" + (rows + listOfNotNull(session)).ifEmpty { listOf("Ничего нет.") }.joinToString("\n"), base)
        }

        /** В этот день сессия, а есть ли экзамен, неизвестно. */
        private fun session(day: GroupDay): String? = day.examsUnknown?.let { "${on(day.date).cap()} сессия, $it." }

        /** Оговорка к найденной паре: до неё есть день, экзамены которого неизвестны. */
        private fun earlier(blind: String?) = blind?.let { "\n\n$it Экзамен может быть раньше." }.orEmpty()

        suspend fun reply(): Reply = when {
            !m.week -> single()
            m.intent == Intent.START -> byDay("Начало пар") { d -> "с ${d.items.minOf { it.time.take(5) }}" }
            m.intent == Intent.END -> byDay("Конец пар") { d -> "до ${hhmm(d.items.maxOf { span(it).second })}" }
            m.intent == Intent.COUNT -> byDay((if (what.isEmpty()) "" else "${what.cap()}, ") .plus("пары за неделю").cap()) { d ->
                slots(d.items.filter(::fits)).size.takeIf { it > 0 }?.let { plural(it, "пара", "пары", "пар") }
            }
            m.intent == Intent.WINDOWS -> byDay("Окна") { d -> gaps(d).ifEmpty { null }?.joinToString(", ") { (from, to) -> "${hhmm(from)}–${hhmm(to)}" } }
            m.intent == Intent.WHEN -> byDay(what.cap()) { d ->
                d.items.filter(::fits).ifEmpty { null }?.joinToString("") { "\n" + line(it) }
            }
            else -> single()
        }

        private suspend fun single(): Reply = when (m.intent!!) {
            Intent.WEEK -> week()
            Intent.NEXT -> next()
            Intent.NOW, Intent.LEFT -> current()
            Intent.START -> start()
            Intent.END -> onDay(m.date ?: now.today) { day ->
                val end = day.items.mapNotNull { lessonMinutes(it.time)?.second }.maxOrNull()
                when {
                    end == null -> day.items.joinToString("\n") { line(it) }
                    day.date == now.today && end <= now.minute -> "Пары на сегодня закончились в ${hhmm(end)}."
                    else -> "${on(day.date).cap()} пары до <b>${hhmm(end)}</b>." + if (day.date == now.today) " Осталось ${duration(end - now.minute)}." else ""
                }
            }
            Intent.WINDOWS -> onDay(m.date ?: now.today) { windows(it) }
            Intent.COUNT -> onDay(m.date ?: now.today) { day ->
                val slots = slots(day.items.filter(::fits))
                if (slots.isEmpty()) "${on(day.date).cap()} таких пар нет: $what." else "${on(day.date).cap()} ${plural(slots.size, "пара", "пары", "пар")}: " + slots.joinToString(", ") { s -> "${s[0].time.take(5)} ${escape(s[0].subject)}" } + "."
            }
            Intent.PAIR -> onDay(m.date ?: now.today) { pair(it) }
            Intent.WHEN -> whenSubject()
            Intent.ROOM, Intent.TEACHER_OF -> about()
            Intent.VACATION -> vacation()
            Intent.EXAMS -> exams()
            Intent.FREE_DAYS -> freeDays()
            Intent.SUBJECTS -> subjects()
            else -> day(m.date ?: now.today)
        }

        private suspend fun day(date: LocalDate): Reply {
            val day = table.day(date) ?: return notLoaded()
            return Reply(day.html, base.copy(date = date, shown = slots(day.items).singleOrNull()?.shown()), rich = true, startParam = day.startParam)
        }

        private fun notLoaded() = Reply("Расписание $name сейчас не загружается, попробуйте позже.", base)

        /** Ответ про день, где есть пары; нет – почему. */
        private suspend fun onDay(date: LocalDate, text: (GroupDay) -> String): Reply {
            val day = table.day(date) ?: return notLoaded()
            session(day)?.let { return Reply(it, base.copy(date = date), startParam = day.startParam) }
            return Reply(if (day.items.isEmpty()) "${on(date).cap()} пар нет: ${reason(day)}." else text(day), base.copy(date = date, shown = shown), startParam = day.startParam)
        }

        private suspend fun start(): Reply {
            // Без дня – ближайшее начало: первый день с ещё не начавшимися парами или с неизвестными экзаменами.
            val date = m.date ?: table.ahead(now.today).firstOrNull { d ->
                val day = table.day(d)
                day != null && (day.examsUnknown != null || day.items.isNotEmpty() && (d > now.today || day.items.minOf { span(it).first } > now.minute))
            } ?: now.today.plus(1, DateTimeUnit.DAY)
            return onDay(date) { day -> "${on(date).cap()} пары с <b>${day.items.minOf { it.time.take(5) }}</b>.\n\n" + slots(day.items).first().joinToString("\n") { line(it) } }
        }

        private suspend fun week(): Reply {
            val from = now.week(m)
            // Воскресенье – только если в нём занятия: у заочников бывает.
            val days = weekDates().map { table.day(it) ?: return notLoaded() }.filter { it.date.dayOfWeek.isoDayNumber < 7 || it.items.isNotEmpty() }
            val label = weekName(table.weekType(from))?.let { ", $it" }.orEmpty()
            val body = days.joinToString("\n\n") { day ->
                "<b>${shortDay(day.date)}</b>\n" +
                    if (day.items.isEmpty()) reason(day) else day.items.joinToString("\n") { "${it.time.take(5)} ${escape(it.subject)}${kind(it)}${room(it)}" }
            }
            val last = days.last().date
            return Reply("<b>$name</b>, ${RU.dayMonth(from)} – ${RU.dayMonth(last)}$label\n\n$body", base.copy(date = from), startParam = days[0].startParam)
        }

        /**
         * Занятия одного времени, начиная с [after]; по умолчанию – ещё не начавшиеся. Вторым – что
         * известно о сессии до первого найденного: там может быть экзамен раньше него.
         */
        private suspend fun upcoming(limit: Int, after: Shown? = null, running: Boolean = false, fits: (DayLesson) -> Boolean = { true }): Pair<List<List<DayLesson>>, String?> {
            val out = ArrayList<List<DayLesson>>()
            var blind: String? = null
            for (date in table.ahead(after?.date ?: now.today)) {
                val day = table.day(date) ?: continue
                if (out.isEmpty() && blind == null && date >= now.today) blind = session(day)
                for (slot in slots(day.items.filter(fits))) {
                    val (start, end) = span(slot[0])
                    val later = if (after != null) date > after.date || start > startOf(after.time)
                    else date > now.today || start > now.minute || (running && end > now.minute)
                    if (later) out += slot
                    if (out.size == limit) return out to blind
                }
            }
            return out to blind
        }

        private suspend fun next(): Reply {
            val (found, blind) = upcoming(1, m.after)
            val slot = found.firstOrNull() ?: return Reply(blind ?: "Ближайших пар в расписании $name нет.", base)
            val head = if (m.after != null) "Потом, ${on(slot[0].date)}" else "Следующая пара ${on(slot[0].date)}"
            val left = span(slot[0]).first - now.minute
            val soon = if (m.after == null && slot[0].date == now.today) ", через ${duration(left)}" else ""
            return Reply("$head$soon:\n\n" + slot.joinToString("\n") { line(it) } + earlier(blind), base.shown(slot).copy(intent = Intent.NEXT))
        }

        private suspend fun current(): Reply {
            val day = table.day(now.today) ?: return notLoaded()
            session(day)?.let { return Reply(it, base) }
            val slot = slots(day.items).firstOrNull { now.minute in span(it[0]).let { (s, e) -> s until e } }
            if (slot == null) {
                val next = next()
                return Reply("Сейчас пары нет. ${next.html}", next.dialog)
            }
            val left = "До конца пары <b>${duration(span(slot[0]).second - now.minute)}</b>, она до ${hhmm(span(slot[0]).second)}."
            val rest = slots(day.items).count { span(it[0]).first > now.minute }
            val then = if (rest == 0) "Это последняя пара на сегодня." else "После неё сегодня ещё ${plural(rest, "пара", "пары", "пар")}."
            val html = if (m.intent == Intent.LEFT) "$left $then" else "Сейчас идёт:\n\n${slot.joinToString("\n") { line(it) }}\n\n$left"
            return Reply(html, base.shown(slot))
        }

        private fun gaps(day: GroupDay): List<Pair<Int, Int>> = slots(day.items).map { span(it[0]) }
            .zipWithNext().map { (a, b) -> a.second to b.first }.filter { it.second - it.first > WINDOW_MINUTES }

        private fun windows(day: GroupDay): String {
            val gaps = gaps(day)
            return if (gaps.isEmpty()) "${on(day.date).cap()} окон нет." else "Окна ${on(day.date)}:\n" +
                gaps.joinToString("\n") { (from, to) -> "${hhmm(from)}–${hhmm(to)}, ${duration(to - from)}" }
        }

        private fun pair(day: GroupDay): String {
            // «Последняя лекция», «первая лаба» – среди таких же; «третья пара» – среди всех.
            val slots = slots(if (m.pair == LAST_PAIR || m.pair == 1) day.items.filter(::fits) else day.items)
            if (slots.isEmpty()) return "${on(day.date).cap()} таких пар нет: $what."
            shown = (if (m.pair == LAST_PAIR) slots.last() else slots.first()).shown()
            if (what.isNotEmpty() && m.pair == 1) return "${on(day.date).cap()} первая такая пара:\n\n" + slots.first().joinToString("\n") { line(it) }
            if (m.pair == LAST_PAIR) return "Последняя пара ${on(day.date)}:\n\n" + slots.last().joinToString("\n") { line(it) }
            val n = m.pair!!
            val bell = bells().getOrNull(n - 1)?.let(::lessonMinutes) ?: return "Столько пар в день не бывает: их ${bells().size}."
            // Время пары у части занятий сдвинуто – считаем по пересечению со звонком.
            val slot = slots.filter { overlap(span(it[0]), bell) > 0 }.maxByOrNull { overlap(span(it[0]), bell) }
            shown = if (slot != null) slot.shown() else shown.takeIf { n == 1 }
            if (slot == null && n == 1) return "Первая пара ${on(day.date)} не с ${hhmm(bell.first)}, а позже:\n\n" + slots.first().joinToString("\n") { line(it) }
            return if (slot != null) "$n-я пара ${on(day.date)}:\n\n" + slot.joinToString("\n") { line(it) }
            else "$n-й пары (${hhmm(bell.first)}) ${on(day.date)} нет. Пары: " + slots.joinToString(", ") { "${it[0].time.take(5)} ${escape(it[0].subject)}" } + "."
        }

        private fun fits(l: DayLesson) = (m.subject == null || l.subject == m.subject) && (m.type == null || l.type == m.type)

        /** «Физика», «лабораторная», «Физика, лабораторная» – о чём спросили. */
        private val what = listOfNotNull(m.subject?.let(::escape), m.type?.let { TYPE_NAMES[it] }).joinToString(", ")

        private suspend fun whenSubject(): Reply {
            val onDate = m.date?.let { d -> table.day(d) ?: return notLoaded() }
            val asked = onDate?.items.orEmpty().filter(::fits)
            if (asked.isNotEmpty()) return Reply("$what ${on(m.date!!)}:\n\n".cap() + asked.joinToString("\n") { line(it) }, base.shown(asked))
            val (near, blind) = upcoming(if (m.after != null || m.date != null) 1 else 3, m.after, running = true, ::fits)
            onDate?.let(::session)?.let { return Reply(it, base) }
            val none = if (m.date != null) "${on(m.date).cap()} нет: $what. " else ""
            if (near.isEmpty()) return Reply(none + (blind?.let { "$it " } ?: "") + "Ближайших занятий в расписании нет: $what.", base)
            return Reply(
                (if (none.isEmpty()) "<b>${what.cap()}</b>\n\n" else "${none}Ближайшее занятие:\n\n") +
                    near.flatten().groupBy { it.date }.entries.joinToString("\n\n") { (date, items) -> "${on(date).cap()}\n" + items.joinToString("\n") { line(it) } } + earlier(blind),
                base.shown(near[0]).copy(date = null),
            )
        }

        /** «Где?» и «кто ведёт?» – про показанную пару, предмет, день или то, что идёт и будет. */
        private suspend fun about(): Reply {
            val keep = if (m.about != null) base.copy(intent = Intent.NEXT, date = m.about.date, shown = m.about) else base
            if (m.intent == Intent.TEACHER_OF && (m.subject != null || m.type != null) && m.date == null) {
                val rows = table.lessons.filter(::fits).filter { it.teacher.isNotBlank() }.groupBy({ it.subject to it.type }, { it.teacher }).entries
                    .map { (k, who) -> "${escape(k.first)}, ${TYPE_NAMES[k.second]}: <b>${escape(who.distinct().joinToString("; "))}</b>" }
                return Reply(if (rows.isEmpty()) "Преподаватель в расписании не указан: $what." else rows.distinct().joinToString("\n"), base)
            }
            val date = m.about?.date ?: m.date
            var blind: String? = null
            val items = when {
                m.about != null -> table.day(m.about.date)?.items.orEmpty().filter { it.time == m.about.time }
                date != null -> table.day(date)?.items.orEmpty().filter(::fits)
                else -> upcoming(1, running = true, fits = ::fits).also { blind = it.second }.first.firstOrNull().orEmpty()
            }
            if (items.isEmpty()) return Reply((if (date != null) table.day(date)?.let(::session) else blind) ?: if (date != null) "${on(date).cap()} таких пар нет." else "Ближайших занятий в расписании нет.", keep)
            val rows = items.joinToString("\n") { l ->
                val value = if (m.intent == Intent.ROOM) l.room.ifBlank { "аудитория не указана" }.let { if (l.room.isBlank()) it else "ауд. $it" }
                else l.teacher.ifBlank { "преподаватель не указан" }
                "<b>${escape(value)}</b> – ${escape(l.subject)}${kind(l)}, ${dash(l.time)}"
            }
            // День не называли – разговор о паре, и «а потом?» – следующая за ней, а не завтра.
            val next = if (m.about != null) keep else if (m.date == null) base.shown(items).copy(date = null) else base.copy(shown = slots(items).singleOrNull()?.shown())
            return Reply("${on(items[0].date).cap()}\n$rows" + earlier(blind), next)
        }

        private fun vacation(): Reply {
            val calendar = table.calendar ?: return Reply(if (!table.certain) "График учебного процесса сейчас не загружается, попробуйте позже." else "График учебного процесса для $name не нашёлся, поэтому каникул не знаю.", base)
            val period = calendar.semesters.flatMap { it.activities }
                .filter { it.type == ActivityType.VACATION && it.end != null && it.end!! >= now.today }.minByOrNull { it.start }
                ?: return Reply("Каникул впереди в графике $name пока нет.", base)
            val end = RU.dayMonth(period.end!!)
            return Reply(
                if (now.today >= period.start) "Каникулы идут, до <b>$end</b> включительно."
                else "Каникулы с <b>${RU.dayMonth(period.start)}</b> по <b>$end</b>, до них ${plural(now.today.daysUntil(period.start), "день", "дня", "дней")}.",
                base,
            )
        }

        private suspend fun exams(): Reply {
            val session = table.calendar?.examSession(now.today)?.let { "Сессия по графику: ${RU.dayMonth(it.start)} – ${RU.dayMonth(it.end)}." }
            val all = table.exams()
            // Экзамен бывает и по предмету, которого в недельном расписании нет: ищем слово среди экзаменов.
            val asked = m.subject ?: m.unknownSubject?.let { word -> understand(word, Known(emptyList(), emptyList(), all.orEmpty().map { it.subject }.distinct()), now.today).subject }
            if (m.unknownSubject != null && asked == null && all != null) {
                return Reply("Экзамена «${escape(m.unknownSubject)}» в расписании $name нет." + (if (all.isEmpty()) "" else "\n\nЕсть: ${all.joinToString(", ") { escape(it.subject) }}."), base, notFound = true)
            }
            val exams = all?.filter { it.date >= now.today && (asked == null || it.subject == asked) && byTeacher(it) && (if (m.week) it.date in weekDates() else m.date == null || it.date == m.date) }
            val text = when {
                !exams.isNullOrEmpty() -> exams.joinToString("\n\n") { "<b>${RU.dayMonth(it.date)}</b>\n${line(it)}" }
                exams != null -> "Впереди таких экзаменов в расписании нет."
                !table.examsLoaded() -> "Расписание экзаменов сейчас не загружается, попробуйте позже."
                else -> table.examsFrom()?.let { RU.examsAvailableFrom.replace("{date}", RU.dayMonth(it)) } ?: "Расписания экзаменов пока нет."
            }
            return Reply(listOfNotNull(session, text).joinToString("\n\n"), base)
        }

        /** «Экзамен у Кашина» – свой экзамен, который он принимает. */
        private fun byTeacher(l: DayLesson): Boolean {
            fun surname(s: String) = s.substringBefore(' ').lowercase().replace('ё', 'е')
            return m.teacher == null || names(l.teacher).any { surname(it) in (m.teacherAlso + m.teacher).map(::surname) }
        }

        private suspend fun freeDays(): Reply {
            val from = m.date?.let { maxOf(monday(it), now.today) } ?: now.today
            val dates = if (m.week) weekDates().filter { it >= now.today } else (0..13).map { from.plus(it, DateTimeUnit.DAY) }
            val (unsure, known) = dates.map { table.day(it) ?: return notLoaded() }.partition { it.examsUnknown != null }
            val days = known.filter { !it.busy }
            val span = if (m.week) "за неделю" else "на две недели"
            val free = if (days.isNotEmpty()) "Дни без пар $span:\n" + days.joinToString("\n") { "${shortDay(it.date)} – ${reason(it)}" }
            else "Свободных дней $span нет.".takeIf { unsure.isEmpty() }
            val unchecked = unsure.firstOrNull()?.let { first ->
                "Не проверить (сессия, ${first.examsUnknown}): " + unsure.joinToString("; ") { shortDay(it.date) } + "."
            }
            return Reply(listOfNotNull(free, unchecked).joinToString("\n\n"), base)
        }

        private fun subjects(): Reply {
            val rows = table.lessons.groupBy { it.subject }.toSortedMap()
                .map { (s, l) -> "• ${escape(s)}" + l.map { it.type }.distinct().filter { it != LessonType.OTHER }.sorted().joinToString(", ") { TYPE_NAMES.getValue(it) }.let { if (it.isEmpty()) "" else " – $it" } }
            return Reply(if (rows.isEmpty()) "В расписании $name занятий нет." else "<b>Предметы $name</b>\n" + rows.joinToString("\n"), base)
        }

        private fun Dialog.shown(slot: List<DayLesson>) = copy(date = slot[0].date, shown = slot[0].let { Shown(it.date, it.time) })
        private fun List<DayLesson>.shown() = Shown(this[0].date, this[0].time)

        private fun on(date: LocalDate) = onDate(date, now.today)
    }

    // ---- Преподаватель ----

    /** Справочник МАДИ (лежит – имена из ночного снимка) вместе с заочными. */
    suspend fun teachers(): List<ScheduleSubject.Teacher> {
        val full = runCatching { madi.getTeachers() }.getOrElse {
            snapshot()?.groups?.values.orEmpty().flatMap { w -> w.days.flatMap { it.lessons } }.flatMap { names(it.teacher) }.distinct()
                .mapIndexed { i, name -> Teacher(-1 - i, name) }
        }
        return mergeTeachers(full, schedules.extramural().values.asSequence().flatten().map { it.who }.filter { it.isNotBlank() }.distinct().toList())
    }

    private fun names(raw: String) = raw.split(',', ';').map { it.trim() }.filter { it.isNotEmpty() }

    private class TeacherLessons(val items: List<Pair<DayLesson, List<String>>>, val savedAt: Instant?, val notes: Set<String> = emptySet())

    private suspend fun teacher(m: Meaning, group: GroupRef?, now: Now, asked: Dialog): Reply {
        val own = group?.let { schedules.load(it, now.today) }?.lessons.orEmpty().map { it.teacher }
        val all = teachers()
        val found = (listOf(m.teacher!!) + m.teacherAlso).flatMap { matchTeachers(all, it, own) }.distinct()
        if (found.isEmpty()) return Reply("Преподавателя «${escape(m.teacher)}» в расписании нет.", asked, notFound = true)
        if (found.size > 1) {
            val shorts = found.map { t -> t.fullTimeName ?: initials(t.displayName) }.distinct()
            return if (shorts.size < 2) Reply("Полных тёзок с такими инициалами несколько, откройте нужного в приложении: ${found.joinToString("; ") { escape(it.displayName) }}.", asked)
            else Reply("Кто именно?", asked, options = shorts.take(6).map { who ->
                val whole = who + when {
                    m.week -> if (now.week(m) > now.today) " след неделя" else " неделя"
                    else -> m.date?.let { d -> " ${d.dayOfMonth}.${d.monthNumber}.${d.year}" } ?: ""
                }
                // Кнопка вмещает немного: с очень длинной фамилией – хотя бы сам преподаватель.
                Option(who, whole.takeIf { it.toByteArray().size <= MAX_OPTION } ?: who)
            })
        }
        val teacher = found.single()
        val name = escape(teacher.displayName)
        // Дальше разговор о найденном: «Кашина А.В.» могло быть и падежом, и другой фамилией.
        val base = asked.copy(teacher = teacher.fullTimeName ?: teacher.displayName)
        val notes = LinkedHashSet<String>()
        fun html(text: String, savedAt: Instant?) = notes.fold(savedAt?.let { withSaved(text, false, it) } ?: text) { all, note -> withNote(all, false, note) }
        if (m.week) {
            val from = now.week(m)
            var saved: Instant? = null
            val rows = (0..6).mapNotNull { n ->
                val day = teacherDay(teacher, from.plus(n, DateTimeUnit.DAY), now) ?: return Reply("Расписание преподавателя сейчас не загружается, попробуйте позже.", base)
                saved = saved ?: day.savedAt
                notes += day.notes
                day.items.ifEmpty { null }?.joinToString("\n", "<b>${shortDay(from.plus(n, DateTimeUnit.DAY))}</b>\n") { (l, groups) ->
                    "${dash(l.time)} ${escape(l.subject)}${kind(l)}${room(l)}" + if (groups.isEmpty()) "" else " · ${escape(groups.joinToString(", "))}"
                }
            }
            val text = "<b>$name</b>, ${RU.dayMonth(from)} – ${RU.dayMonth(from.plus(6, DateTimeUnit.DAY))}\n\n" +
                if (rows.isEmpty()) "Пар нет." else rows.joinToString("\n\n")
            return Reply(html(text, saved), base)
        }
        // День не назван – сегодня, а если там всё прошло, ближайший с парами.
        val from = m.after?.date?.plus(1, DateTimeUnit.DAY) ?: now.today
        var savedAt: Instant? = null
        for (date in m.date?.let(::listOf) ?: (0..14).map { from.plus(it, DateTimeUnit.DAY) }) {
            val day = teacherDay(teacher, date, now) ?: return Reply("Расписание преподавателя сейчас не загружается, попробуйте позже.", base)
            savedAt = day.savedAt
            notes += day.notes
            val left = day.items.filter { m.date != null || date > now.today || span(it.first).second > now.minute }
            if (left.isEmpty()) continue
            val rows = left.joinToString("\n") { (l, groups) ->
                val running = date == now.today && now.minute in span(l).let { (s, e) -> s until e }
                (if (running) "Сейчас: " else "") + "${dash(l.time)} · <b>${if (l.room.isBlank()) "аудитория не указана" else "ауд. " + escape(l.room)}</b>\n" +
                    "${escape(l.subject)}${kind(l)}" + if (groups.isEmpty()) "" else " · ${escape(groups.joinToString(", "))}"
            }
            return Reply(html("<b>$name</b>, ${onDate(date, now.today)}\n\n$rows", day.savedAt), base.copy(shown = Shown(date, left.last().first.time)))
        }
        return Reply(html("<b>$name</b>: " + if (m.date != null) "${onDate(m.date, now.today)} пар нет." else "в ближайшие две недели пар нет.", savedAt), base)
    }

    private fun initials(full: String) = full.split(' ').let { p -> p[0] + " " + p.drop(1).take(2).joinToString("") { "${it.take(1)}." } }

    /** null – ни МАДИ, ни снимка. */
    private suspend fun teacherDay(t: ScheduleSubject.Teacher, date: LocalDate, now: Now): TeacherLessons? {
        val key = normalizeTeacherKey(t.displayName)
        val extramural = schedules.extramural().flatMap { (group, lessons) ->
            lessons.filter { it.date == date && normalizeTeacherKey(it.who) == key }
                .map { DayLesson(date, it.time, it.subject, if (it.isExam) LessonType.EXAM else LessonType.OTHER, it.who, it.room) to listOf(group) }
        }
        val id = t.fullTimeId ?: return TeacherLessons(merge(extramural), null)
        val weekType = weekTypeForDate(now.today, date, madi.weekTypeOrFallback(), runCatching { madi.getWeekCalendar() }.getOrDefault(emptyList()))
        val dayName = WEEKDAY_NAMES.getOrNull(date.dayOfWeek.isoDayNumber - 1) ?: return TeacherLessons(merge(extramural), null)
        val cached = if (id < 0) null else runCatching { madi.getCachedTeacherSchedule(id) }.getOrNull()?.takeUnless { it.undated }
        val live = cached?.value
        // Пустое расписание бывает и у страницы техработ: если в снимке пары у человека есть, верим снимку.
        val night = if (live == null || live.days.isEmpty()) {
            snapshot()?.takeIf { s -> live == null || s.groups.values.any { w -> w.days.any { d -> d.lessons.any { l -> names(l.teacher).any { normalizeTeacherKey(it) == key } } } } }
        } else null
        val weekly = if (night != null) night.groups.flatMap { (group, week) ->
            week.days.filter { dayName in it.dayOfWeek.lowercase() }.flatMap { it.lessons }
                .filter { l -> l.frequency.occursIn(weekType) && names(l.teacher).any { normalizeTeacherKey(it) == key } }
                .map { DayLesson(date, it.time, it.subject, it.type, it.teacher, it.room) to listOf(group.name) }
        } else (live ?: return null).days.filter { dayName in it.dayOfWeek.lowercase() }.flatMap { it.lessons }.filter { it.frequency.occursIn(weekType) }
            .map { DayLesson(date, it.time, it.subject, it.type, t.displayName, it.room) to it.groups }
        // Недельная сетка МАДИ не знает о каникулах и сессии – сверяемся с графиком групп.
        val merged = merge(weekly)
        val statuses = merged.flatMap { it.second }.distinct().associateWith { statusOf(it, date) }
        val running = merged.filter { (_, groups) -> groups.isEmpty() || groups.any { (statuses[it] ?: DayStatus.Regular) == DayStatus.Regular } }
        // Графика нет ни у одной из групп пары – она может и не состояться.
        val uncertain = running.any { (_, groups) -> groups.any { statuses[it] == null } && groups.none { statuses[it] == DayStatus.Regular } }
        val taught = if (night != null) night.groups.filterValues { week -> week.days.any { d -> d.lessons.any { l -> names(l.teacher).any { normalizeTeacherKey(it) == key } } } }.keys.map { it.name }
        else live?.days.orEmpty().flatMap { d -> d.lessons.flatMap { it.groups } }.distinct()
        val examState = if (id < 0) null else runCatching { madi.getTeacherExams(id) }.getOrNull()
        val exams = (examState as? ExamScheduleState.Ready)?.exams.orEmpty()
            .filter { it.date == date }.map { DayLesson(date, it.dateTime.time.toString(), it.subject, LessonType.EXAM, "", it.room) to emptyList<String>() }
        return TeacherLessons(merge(running + exams + extramural), if (night != null) night.builtAt else cached?.savedAt(now.instant),
            setOfNotNull(
                UNCERTAIN.takeIf { uncertain },
                // Экзамен бывает и в день недели без пар, поэтому смотрим на все группы преподавателя.
                (if (examState == null) "Расписание его экзаменов сейчас не загружается: они могут быть." else "Расписания его экзаменов ещё нет: они могут появиться.")
                    .takeIf { examState !is ExamScheduleState.Ready && taught.any { statusOf(it, date) == DayStatus.ExamSession } },
            ))
    }

    /** null – графика группы нет: не загрузился или не нашёлся. */
    private suspend fun statusOf(group: String, date: LocalDate): DayStatus? =
        runCatching { madi.getGroupCalendar(group) }.getOrNull()?.let { DayStatusResolver.resolve(date, it) }

    /** Поток – одна пара с несколькими группами. */
    private fun merge(items: List<Pair<DayLesson, List<String>>>) =
        items.groupBy({ it.first.copy(teacher = "") }, { it.second }).map { (l, g) -> l to g.flatten().distinct() }.sortedBy { it.first.time }

    // ---- Остальное ----

    private suspend fun weekType(m: Meaning, now: Now, base: Dialog): Reply {
        val calendar = runCatching { madi.getWeekCalendar() }.getOrDefault(emptyList())
        val current = madi.weekTypeOrFallback()
        fun name(date: LocalDate) = weekName(weekTypeForDate(now.today, date, current, calendar))
        val date = m.date ?: now.today
        val next = monday(date).plus(7, DateTimeUnit.DAY)
        val head = if (monday(date) == monday(now.today)) "Сейчас" else "${onDate(date, now.today).cap()} будет"
        return Reply("$head <b>${name(date) ?: "неизвестная неделя"}</b>, с ${RU.dayMonth(next)} – ${name(next) ?: "неизвестно"}.", base)
    }

    private suspend fun weather(m: Meaning, now: Now, base: Dialog): Reply {
        val source = "\n\n<i>Данные ${Weather.SOURCE}</i>"
        if (m.week) {
            val from = maxOf(now.week(m), now.today)
            val rows = (0..6).map { from.plus(it, DateTimeUnit.DAY) }.mapNotNull { d -> weather.brief(d)?.let { "${shortDay(d)}: $it" } }
            return Reply(if (rows.isEmpty()) "Прогноз сейчас не загружается, попробуйте позже." else "<b>Погода у МАДИ</b>\n" + rows.joinToString("\n") + source, base)
        }
        val date = m.date ?: now.today
        val text = weather.describe(date, now.today)
            ?: return Reply(if (date !in now.today..now.today.plus(15, DateTimeUnit.DAY)) "Прогноз есть только на две недели вперёд." else "Прогноз сейчас не загружается, попробуйте позже.", base)
        return Reply("<b>Погода у МАДИ</b>, ${onDate(date, now.today)}\n$text$source", base.copy(date = date))
    }

    fun entry(e: KbEntry, dialog: Dialog?): Reply {
        val link = "$SITE_URL/#/kb/${e.id}"
        // Ссылка внутри ответа не рвётся: обрезаем текст до разметки.
        val answer = e.answer.let { if (it.length > MAX_ANSWER) KnowledgeService.plain(it).take(MAX_ANSWER) + "…" else it }
        val html = buildString {
            var from = 0
            for (l in KnowledgeService.LINK.findAll(answer)) {
                append(escape(answer.substring(from, l.range.first)))
                val (text, to) = l.destructured
                append("<a href=\"${escape(if (to.startsWith("#")) "$SITE_URL/$to" else to).replace("\"", "%22")}\">${escape(text)}</a>")
                from = l.range.last + 1
            }
            append(escape(answer.substring(from)))
        }
        return Reply("<b>${escape(e.question)}</b>\n\n$html\n\n<a href=\"$link\">Открыть в базе знаний</a>", dialog)
    }

    /** Звонки – самые частые времена пар в ночном снимке, не пересекающиеся между собой. */
    private fun bells(): List<String> {
        val times = snapshot()?.groups?.values.orEmpty().flatMap { w -> w.days.flatMap { d -> d.lessons.map { it.time } } }
            .groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.mapNotNull { (t, _) -> lessonMinutes(t)?.let { t to it } }
        val chosen = ArrayList<Pair<String, Pair<Int, Int>>>()
        for (t in times) if (chosen.none { overlap(it.second, t.second) > 0 }) chosen += t
        return if (chosen.size < 5) USUAL_BELLS else chosen.sortedBy { it.second.first }.map { it.first }
    }

    companion object {
        private const val MAX_ANSWER = 3000

        /** Сколько байт вопроса помещается в кнопку: столько даёт Telegram, приложению больше и не нужно. */
        private const val MAX_OPTION = 60

        private const val UNCERTAIN = "Графика учебного процесса нет: в праздник, каникулы или сессию этих пар может не быть."

        /** Ответы, которые от дня не зависят. */
        private val ANY_DAY = setOf(Intent.SUBJECTS, Intent.VACATION, Intent.EXAMS)

        private val HELP = """
            Спросите про расписание обычными словами, можно коротко и с опечатками:

            • <i>что завтра</i>, <i>некст пара</i>, <i>расписание на неделю</i>
            • <i>когда физика</i>, <i>физ где</i>, <i>кто ведёт матан</i>
            • <i>где Иванов в среду</i>, <i>расписание 2бАС1 на пятницу</i>
            • <i>окна в среду</i>, <i>до скольки сегодня</i>, <i>экзы</i>, <i>когда каникулы</i>
            • <i>погода</i>, <i>звонки</i>, <i>числитель или знаменатель</i>

            После ответа можно продолжить: <i>а потом?</i>, <i>а где?</i>, <i>а в пятницу?</i>
            Про учёбу и вуз тоже спрашивайте: поищу ответ в базе знаний.
        """.trimIndent()

        private val TYPE_NAMES = mapOf(
            LessonType.LECTURE to "лекция", LessonType.PRACTICE to "практика", LessonType.LAB to "лабораторная",
            LessonType.OTHER to "занятие", LessonType.EXAM to "экзамен",
        )

        private fun onDate(date: LocalDate, today: LocalDate): String = when (today.daysUntil(date)) {
            -1 -> "вчера"
            0 -> "сегодня"
            1 -> "завтра"
            2 -> "послезавтра"
            else -> "${ON_WEEKDAY[date.dayOfWeek.isoDayNumber - 1]}, ${RU.dayMonth(date)}"
        }

        /** «Ср, 14 октября». */
        private fun shortDay(date: LocalDate) = "${RU.daysShort[date.dayOfWeek.isoDayNumber - 1].lowercase().cap()}, ${RU.dayMonth(date)}"

        private fun reason(day: GroupDay): String = when (day.status) {
            DayStatus.Weekend -> "выходной"
            is DayStatus.Holiday -> "праздник"
            is DayStatus.Vacation -> "каникулы"
            is DayStatus.Internship -> "практика"
            DayStatus.ExamSession -> "сессия, ${day.examsUnknown ?: "экзамена в этот день нет"}"
            DayStatus.NotInSemester -> "вне учебного графика"
            DayStatus.Regular -> if (day.allDay.isEmpty()) "по расписанию свободно" else escape(day.allDay.joinToString(", "))
        }

        private fun weekName(t: WeekType) = when (t) {
            WeekType.NUMERATOR -> "числитель"
            WeekType.DENOMINATOR -> "знаменатель"
            WeekType.UNKNOWN -> null
        }

        private fun slots(items: List<DayLesson>): List<List<DayLesson>> = items.groupBy { it.time }.values.sortedBy { span(it[0]).first }

        /** Экзамен записан одним временем начала – считаем, что идёт полтора часа. */
        private fun span(l: DayLesson): Pair<Int, Int> = lessonMinutes(l.time) ?: startOf(l.time).let { it to it + 90 }

        private fun startOf(time: String): Int = lessonMinutes(time)?.first
            ?: runCatching { LocalTime.parse(time.trim().take(5)) }.getOrNull()?.let { it.hour * 60 + it.minute } ?: 0

        private fun overlap(a: Pair<Int, Int>, b: Pair<Int, Int>) = minOf(a.second, b.second) - maxOf(a.first, b.first)

        private fun kind(l: DayLesson) = if (l.type == LessonType.OTHER) "" else ", ${TYPE_NAMES[l.type]}"
        private fun room(l: DayLesson) = if (l.room.isBlank()) "" else " · ${escape(l.room)}"

        private fun line(l: DayLesson) = "${dash(l.time)} · <b>${escape(l.subject)}</b>${kind(l)}" +
            listOfNotNull(l.room.takeIf { it.isNotBlank() }?.let { "ауд. ${escape(it)}" }, l.teacher.takeIf { it.isNotBlank() }?.let(::escape))
                .joinToString(" · ").let { if (it.isEmpty()) "" else "\n$it" }

        private fun dash(time: String) = escape(time.replace(Regex("\\s*[-–—]\\s*"), "–"))
        private fun hhmm(minutes: Int) = "%02d:%02d".format(minutes / 60, minutes % 60)
        private fun String.cap() = replaceFirstChar(Char::uppercase)

        private fun plural(n: Int, one: String, few: String, many: String) = "$n " + when {
            n % 100 in 11..14 -> many
            n % 10 == 1 -> one
            n % 10 in 2..4 -> few
            else -> many
        }

        private fun duration(minutes: Int): String = listOfNotNull(
            (minutes / 60).takeIf { it > 0 }?.let { "$it ч" }, (minutes % 60).takeIf { it > 0 || minutes < 60 }?.let { "$it мин" },
        ).joinToString(" ")
    }
}
