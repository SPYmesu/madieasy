package su.spyme.madieasy.server.assistant

import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.daysUntil
import kotlinx.datetime.isoDayNumber
import kotlinx.datetime.minus
import kotlinx.datetime.plus
import kotlinx.serialization.Serializable
import su.spyme.madieasy.data.model.LessonType
import su.spyme.madieasy.data.model.latinToCyrillic
import su.spyme.madieasy.data.model.normalizeRoom
import su.spyme.madieasy.server.rollcall.GroupRef

/** О чём вопрос. [example] показываем, когда предлагаем варианты. */
enum class Intent(val example: String) {
    DAY("расписание на завтра"),
    WEEK("расписание на неделю"),
    NEXT("следующая пара"),
    NOW("какая сейчас пара"),
    LEFT("сколько до конца пары"),
    START("во сколько завтра пары"),
    END("до скольки сегодня"),
    WINDOWS("окна завтра"),
    COUNT("сколько пар завтра"),
    PAIR("третья пара завтра"),
    WHEN("когда физика"),
    ROOM("в какой аудитории пара"),
    TEACHER_OF("кто ведёт пару"),
    TEACHER("где преподаватель"),
    WEEK_TYPE("числитель или знаменатель"),
    BELLS("звонки"),
    VACATION("когда каникулы"),
    EXAMS("экзамены"),
    FREE_DAYS("дни без пар"),
    SUBJECTS("какие предметы"),
    WEATHER("погода"),
    HELP("что ты умеешь"),
}

/** Показанное занятие: пары в одно время (подгруппы) – одно и то же. */
@Serializable
data class Shown(val date: LocalDate, val time: String)

/**
 * О чём говорили: по этому понимаем «а потом?». Хранит его тот, кто спрашивает, – бот в памяти,
 * приложение у себя, – и передаёт со следующим вопросом.
 */
@Serializable
data class Dialog(
    val at: Instant,
    val intent: Intent,
    val date: LocalDate? = null,
    val subject: String? = null,
    val type: LessonType? = null,
    val teacher: String? = null,
    /** Группа из вопроса, если спросили не про свою. */
    val group: GroupRef? = null,
    val pair: Int? = null,
    val shown: Shown? = null,
    /** Говорили о целой неделе, на которую приходится [date]. */
    val week: Boolean = false,
)

/** Что известно до разбора: группы и преподаватели МАДИ, предметы группы спрашивающего. */
class Known(groups: List<GroupRef>, teachers: List<String>, val subjects: List<String>) {
    internal val groups: Map<String, GroupRef> = groups.associateBy { normalizeRoom(it.name) }
    internal val surnames: List<String> = teachers.map { it.trim().substringBefore(' ') }.distinct()
}

/** Разобранный вопрос. [intent] `null` или [complete] `false` – правил мало, слово за моделью. */
data class Meaning(
    val intent: Intent? = null,
    val date: LocalDate? = null,
    /** Предмет, как он назван в расписании. */
    val subject: String? = null,
    val type: LessonType? = null,
    /** Фамилия, как в справочнике, и инициалы, если их назвали. */
    val teacher: String? = null,
    /** Другие фамилии, которые могли иметь в виду: «расписание Иванова» – и Иванов, и Иванова. */
    val teacherAlso: List<String> = emptyList(),
    val group: GroupRef? = null,
    /** Похоже на группу, но такой нет. */
    val unknownGroup: String? = null,
    /** Предмет назвали, но у группы его нет. */
    val unknownSubject: String? = null,
    /** Номер пары; [LAST_PAIR] – последняя. */
    val pair: Int? = null,
    /** Искать занятие после этого. */
    val after: Shown? = null,
    /** Вопрос про это, только что показанное занятие. */
    val about: Shown? = null,
    /** Вопрос о целой неделе – той, на которую приходится [date] (нет – текущей). */
    val week: Boolean = false,
    /** Правила поняли каждое слово. */
    val complete: Boolean = false,
    /** Самостоятельный вопрос посреди разговора о чужой группе: он снова о своей. */
    val standalone: Boolean = false,
)

const val LAST_PAIR = 0

private val MONTHS = listOf("янв", "фев", "мар", "апр", "ма", "июн", "июл", "авг", "сен", "окт", "ноя", "дек")
private val NUMERIC_DATE = Regex("""(?<!\d)(\d{1,2})[./](\d{1,2})(?:[./](\d{4}|\d{2}))?(?!\d)""")
private val WORD_DATE = Regex("""(?<!\d)(\d{1,2})\s+(янв|фев|мар|апр|ма[йя]|июн|июл|авг|сен|окт|ноя|дек)\p{L}*""")
private val DAY_OF_MONTH = Regex("""(?<!\d)(\d{1,2})(?:\s*-?го|\s+числа)(?!\p{L})""")
private val SHIFT = Regex("""через\s+(?:(\d{1,2}|две|два|три|четыре|пять)\s+)?(день|дня|дней|недел\p{L}*|месяц\p{L}*)""")
private val GROUP_LIKE = Regex("""\d[а-я]{1,3}[а-я]*\d*[а-я]?\d*""")
private val NUMBER_WORDS = mapOf("два" to 2, "две" to 2, "три" to 3, "четыре" to 4, "пять" to 5)

private val SPLIT_AFTER_TOMORROW = Regex("""(?<!\p{L})после\s+завтра(?!\p{L})""")
/** «Иванов И. А.»: отдельные «и», «а», «с» иначе сошли бы за союзы и предлоги. */
private val SPLIT_INITIALS = Regex("""(?<=\s)(\p{L})\.\s+(\p{L})\.?(?!\p{L})""")
private val SPLIT_BEFORE_YESTERDAY = Regex("""(?<!\p{L})поза\s+вчера(?!\p{L})""")

/** Вопросы, на которые можно ответить за целую неделю. */
private val WEEKLY = setOf(
    Intent.START, Intent.END, Intent.WINDOWS, Intent.COUNT, Intent.WHEN, Intent.TEACHER, Intent.EXAMS, Intent.FREE_DAYS, Intent.WEATHER,
)

/** Вопросы, в которых можно сменить день: «а в пятницу?» после них – про то же самое. */
private val DATED = setOf(
    Intent.DAY, Intent.WEEK, Intent.START, Intent.END, Intent.WINDOWS, Intent.COUNT, Intent.PAIR,
    Intent.WHEN, Intent.ROOM, Intent.TEACHER_OF, Intent.TEACHER, Intent.WEATHER,
)

/** Вопросы о группе: «а у 2бАС2?» после них – про то же самое. */
private val OF_GROUP = DATED - setOf(Intent.TEACHER, Intent.WEATHER) +
    setOf(Intent.NEXT, Intent.NOW, Intent.LEFT, Intent.VACATION, Intent.EXAMS, Intent.FREE_DAYS, Intent.SUBJECTS)

/**
 * Разбор вопроса правилами: раскладка, сленг, опечатки, дата, группа, преподаватель, предмет, номер
 * пары. [dialog] – о чём говорили только что; устаревший вызывающий не передаёт.
 */
fun understand(text: String, known: Known, today: LocalDate, dialog: Dialog? = null): Meaning =
    Parser(known, today, dialog).parse(text)

private class Parser(private val known: Known, private val today: LocalDate, private val dialog: Dialog?) {

    private val words = ArrayList<Word>()
    private var date: LocalDate? = null
    private var shiftDays: Int? = null
    private val weekday get() = WEEKDAY_WORDS.indexOfFirst { it in words }

    /** Начали с «а» или «и»: «а в пятницу что?» – разговор продолжается. */
    private var goesOn = false

    /** Сдвиг на целые недели: «через неделю», но не «в среду через неделю». */
    private val wholeWeeks get() = weekday < 0 && (shiftDays ?: 1) % 7 == 0
    private var subjects: Set<String>? = null
    private var subjectWord: String? = null
    private var surname: String? = null
    private var otherSurnames: List<String> = emptyList()
    private var group: GroupRef? = null
    private var unknownGroup: String? = null
    private var unknown = 0

    fun parse(text: String): Meaning {
        val clean = fixLayout(text.lowercase().replace('ё', 'е').trim())
        if (clean.none { it.isLetterOrDigit() }) return Meaning(Intent.HELP, complete = true)
        goesOn = clean.startsWith("а ") || clean.startsWith("и ")
        // Послезавтра часто пишут раздельно, а «после» само по себе – продолжение разговора.
        readTokens(takeDates(clean.replace(SPLIT_INITIALS, "$1.$2.").replace(SPLIT_AFTER_TOMORROW, "послезавтра").replace(SPLIT_BEFORE_YESTERDAY, "позавчера")))
        return meaning()
    }

    // ---- Слова ----

    /** «pfdnhf» → «завтра». Слова меняем, только если после замены узнали хотя бы одно. */
    private fun fixLayout(s: String): String {
        val parts = s.split(Regex("\\s+"))
        fun latin(p: String) = p.any { it in 'a'..'z' } && p.none { it in 'а'..'я' }
        if (parts.none(::latin)) return s
        val fixed = parts.map { p ->
            if (!latin(p) || Lexicon.find(p.trim(*PUNCTUATION)) != null) return@map p
            // Знак в конце – либо буква («c,» – «сб»), либо и правда знак.
            listOf(p.replace('&', '?'), p.trimEnd(*PUNCTUATION, '&')).map { latinToCyrillic(it).replace('ё', 'е') }
                .firstOrNull { recognized(it.trim(*PUNCTUATION)) } ?: latinToCyrillic(p.trimEnd(*PUNCTUATION, '&')).replace('ё', 'е')
        }
        return if (fixed.zip(parts).any { (f, p) -> f != p && recognized(f.trim(*PUNCTUATION)) }) fixed.joinToString(" ") else s
    }

    private fun recognized(t: String) = Lexicon.find(t) != null || normalizeRoom(t) in known.groups || findSubjects(t) != null ||
        aliasOf(t) != null || surnamesOf(t).isNotEmpty()

    private fun takeDates(s: String): String {
        var rest = s
        fun take(regex: Regex, read: (MatchResult) -> LocalDate?) {
            if (date != null) return
            val m = regex.find(rest) ?: return
            date = read(m) ?: return
            rest = rest.replaceRange(m.range, " ")
        }
        take(NUMERIC_DATE) { m -> dateOf(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toIntOrNull()) }
        take(WORD_DATE) { m -> dateOf(m.groupValues[1].toInt(), MONTHS.indexOfFirst { m.groupValues[2].startsWith(it) } + 1, null) }
        take(DAY_OF_MONTH) { m ->
            (0..61).map { today.plus(it, DateTimeUnit.DAY) }.firstOrNull { it.dayOfMonth == m.groupValues[1].toInt() }
        }
        SHIFT.find(rest)?.let { m ->
            val n = m.groupValues[1].let { NUMBER_WORDS[it] ?: it.toIntOrNull() ?: 1 }
            val unit = m.groupValues[2]
            shiftDays = if (unit.startsWith("недел")) n * 7 else if (unit.startsWith("месяц")) today.daysUntil(today.plus(n, DateTimeUnit.MONTH)) else n
            rest = rest.replaceRange(m.range, " ")
        }
        return rest
    }

    private fun dateOf(day: Int, month: Int, year: Int?): LocalDate? {
        val full = year?.let { if (it < 100) 2000 + it else it }
        val date = runCatching { LocalDate(full ?: today.year, month, day) }.getOrNull() ?: return null
        // Без года дата, прошедшая больше недели назад, – это уже следующий год.
        return if (full == null && date < today.minus(7, DateTimeUnit.DAY)) date.plus(1, DateTimeUnit.YEAR) else date
    }

    private fun readTokens(s: String) {
        val tokens = s.split(Regex("[\\s,;:!?()«»\"]+")).map { it.trim(*PUNCTUATION) }.filter { it.isNotEmpty() }
        var i = 0
        while (i < tokens.size) {
            val taken = takeGroup(tokens, i)
            if (taken > 0) { i += taken; continue }
            readToken(tokens, i)
            i++
        }
    }

    /** Сколько слов с [from] заняла группа: «2бас1» или «2 бас 1». */
    private fun takeGroup(tokens: List<String>, from: Int): Int {
        if (!tokens[from][0].isDigit()) return 0
        for (n in 3 downTo 1) {
            if (from + n > tokens.size) continue
            val name = normalizeRoom(tokens.subList(from, from + n).joinToString(""))
            known.groups[name]?.let { group = it; return n }
        }
        val name = normalizeRoom(tokens[from])
        // «3пара», «1ая» – номер пары без пробела.
        val glued = name.drop(1)
        if (name[0] in '1'..'8' && (glued in ORDINAL_ENDINGS || Lexicon.find(glued) == Word.PAIR)) {
            words += ORDINAL_WORDS[name[0] - '1']
            Lexicon.find(glued)?.let { words += it }
            return 1
        }
        if (!GROUP_LIKE.matches(name) || Lexicon.find(tokens[from]) != null) return 0
        unknownGroup = name
        return 1
    }

    private fun readToken(tokens: List<String>, i: Int) {
        val t = tokens[i]
        // «Неделькин» и «Субботин» – не «неделя» и «суббота»: фамилия заметно длиннее общей основы.
        val names = surnamesOf(t)
        Lexicon.stemOf(t)?.let { stem -> if (names.any { it.length >= stem.length + 2 }) return takeSurname(t, names, tokens.getOrNull(i - 1)) }
        Lexicon.find(t)?.let { words += it; return }
        val nextToPair = listOfNotNull(tokens.getOrNull(i + 1), tokens.getOrNull(i - 1)).any { Lexicon.find(it) == Word.PAIR }
        val number = t.toIntOrNull()
        if (number != null && number in 1..8 && nextToPair) { words += ORDINAL_WORDS[number - 1]; return }
        // «Теплов» – не «Теплотехника»: фамилия совпала целиком, а предмет только началом.
        if (names.isNotEmpty() && known.subjects.flatMap(::subjectWords).none { it.commonPrefixWith(t).length >= surnameBase(plain(names[0])).first.length }) {
            return takeSurname(t, names, tokens.getOrNull(i - 1))
        }
        if (takeSubject(t)) return
        if (names.isNotEmpty()) return takeSurname(t, names, tokens.getOrNull(i - 1))
        // Инициалы после фамилии.
        if (surname != null && t.replace(".", "").length <= 2) {
            surname += " $t"
            otherSurnames = otherSurnames.map { "$it $t" }
            return
        }
        Lexicon.guess(t)?.let { words += it; return }
        if (t.length >= 5) known.subjects.flatMap { subjectWords(it) }.firstOrNull { it.length >= 5 && distance(t, it) == 1 }
            ?.let { if (takeSubject(it)) return }
        if (t.length >= 6) known.surnames.singleOrNull { distance(t, plain(it)) == 1 }?.let { surname = it; return }
        unknown++
    }

    // ---- Предмет ----

    private fun takeSubject(t: String): Boolean {
        val found = findSubjects(t)
        if (found == null) {
            aliasOf(t) ?: return false
            subjectWord = subjectWord ?: t
            return true
        }
        // «физическая культура»: каждое следующее слово сужает выбор.
        subjects = subjects?.intersect(found)?.ifEmpty { null } ?: subjects ?: found
        return true
    }

    private fun aliasOf(t: String): String? =
        SUBJECT_ALIASES.filter { (short, _) -> fitsAlias(t, short) }.maxByOrNull { it.first.length }?.second

    private fun findSubjects(t: String): Set<String>? {
        aliasOf(t)?.split('|')?.forEach { variant ->
            val parts = variant.split(' ')
            known.subjects.filter { s -> parts.all { p -> subjectWords(s).any { it.startsWith(p) } } }
                .ifEmpty { null }?.let { return it.toSet() }
        }
        if (t.length < 4 || t.startsWith("курс")) return null
        // Окончание слова не важно: «философии», «логистику».
        val stem = t.take(maxOf(4, t.length - 2))
        return known.subjects.filter { s -> subjectWords(s).any { it.startsWith(stem) } }.ifEmpty { null }?.toSet()
    }

    private fun subjectWords(s: String) = s.lowercase().replace('ё', 'е').split(Regex("[^\\p{L}\\p{N}]+")).filter { it.length > 2 }

    /** «физика» – это «Физика», а не «Пропедевтический курс физики»: короткое название точнее. */
    private fun subject(): String? = subjects?.minByOrNull { it.length }

    // ---- Преподаватель ----

    private fun plain(name: String) = name.lowercase().replace('ё', 'е')

    /** Фамилии, которые [t] может означать в каком-нибудь падеже. */
    private fun surnamesOf(t: String): List<String> = if (t.length < 4) emptyList() else known.surnames.filter { isSurname(t, plain(it)) }

    /** «где Иванова» – она, «у Иванова» – он, «расписание Иванова» – неясно, спросим. */
    private fun takeSurname(t: String, names: List<String>, before: String?) {
        val (exact, inflected) = names.partition { plain(it) == t }
        val fit = when {
            exact.isEmpty() || inflected.isEmpty() -> names
            before in setOf("у", "к", "с", "от", "про") -> inflected
            before == null || Lexicon.find(before) == Word.WHERE -> exact
            else -> exact + inflected
        }
        surname = fit.first()
        otherSurnames = fit.drop(1)
    }

    /** [t] – фамилия [name] в любом падеже. */
    private fun isSurname(t: String, name: String): Boolean {
        if (t == name) return true
        val (base, endings) = surnameBase(name)
        return base.length >= 3 && t.startsWith(base) && t.removePrefix(base) in endings
    }

    /** Неизменная часть фамилии и её окончания в косвенных падежах. */
    private fun surnameBase(name: String): Pair<String, Set<String>> = when {
            name.endsWith("ий") || name.endsWith("ый") || name.endsWith("ой") -> name.dropLast(2) to ADJECTIVE_ENDINGS
            name.endsWith("ая") -> name.dropLast(2) to setOf("ой", "ую")
            name.endsWith("а") || name.endsWith("я") -> name.dropLast(1) to setOf("ой", "ей", "у", "ю", "е", "ы", "и")
            name.last() in "оеиуыэю" -> name to emptySet()
            else -> name.trimEnd('ь', 'й') to setOf("а", "я", "у", "ю", "ым", "им", "ом", "ем", "е")
    }

    // ---- Смысл ----

    private fun has(vararg w: Word) = w.any { it in words }

    /** Рядом ли стоят слова: «до скольки» – не то же, что «сколько до». */
    private fun together(first: Word, second: Word) = words.zipWithNext().any { it.first == first && it.second == second }

    private fun meaning(): Meaning {
        val type = when {
            has(Word.LAB) -> LessonType.LAB
            has(Word.LECTURE) -> LessonType.LECTURE
            has(Word.PRACTICE) -> LessonType.PRACTICE
            else -> null
        }
        val pair = ORDINAL_WORDS.indexOfFirst { it in words }.takeIf { it >= 0 }?.plus(1) ?: LAST_PAIR.takeIf { has(Word.LAST) }
        val subject = subject()
        val shift = shiftDays
        val nextWeek = has(Word.NEXT) && has(Word.WEEK)
        // «а через неделю», «а накануне» – от показанного дня; в вопросе со своими словами – от сегодня.
        val bare = unknown == 0 && surname == null && subject == null && subjectWord == null && group == null && unknownGroup == null &&
            words.all { it in setOf(Word.FILLER, Word.IN, Word.EVE, Word.NEXT, Word.DAY) }
        val shownDay = dialog?.takeIf { bare }?.let { d -> (d.date ?: d.shown?.date)?.takeIf { !(d.week || d.intent == Intent.WEEK) || wholeWeeks } }
        val spoken = when {
            date != null -> date
            has(Word.TODAY) -> today
            has(Word.TOMORROW) -> today.plus(1, DateTimeUnit.DAY)
            has(Word.AFTER_TOMORROW) -> today.plus(2, DateTimeUnit.DAY)
            has(Word.YESTERDAY) -> today.minus(1, DateTimeUnit.DAY)
            has(Word.BEFORE_YESTERDAY) -> today.minus(2, DateTimeUnit.DAY)
            has(Word.EVE) -> (shownDay ?: today).minus(1, DateTimeUnit.DAY)
            weekday >= 0 && shift != null && shift % 7 == 0 -> monday(today.plus(shift, DateTimeUnit.DAY)).plus(weekday, DateTimeUnit.DAY)
            shift != null -> (shownDay ?: today).plus(shift, DateTimeUnit.DAY)
            weekday >= 0 && has(Word.NEXT) -> monday(today).plus(7 + weekday, DateTimeUnit.DAY)
            weekday >= 0 -> today.plus((weekday + 1 - today.dayOfWeek.isoDayNumber + 7) % 7, DateTimeUnit.DAY)
            has(Word.NEXT) && has(Word.DAY) && !nextWeek -> (shownDay ?: today).plus(1, DateTimeUnit.DAY)
            nextWeek -> today.plus(7, DateTimeUnit.DAY)
            else -> null
        }
        val wholeWeek = has(Word.WEEK) && (spoken == null || (nextWeek && date == null && weekday < 0))
        val named = subject != null || subjectWord != null || type != null
        val direct = intent(spoken, named, pair, wholeWeek).let { i ->
            // В строке «когда» есть и аудитория, и преподаватель; день и номер пары на неделю – это сама неделя.
            if (!wholeWeek) i else when (i) {
                Intent.ROOM -> if (named) Intent.WHEN else Intent.WEEK
                Intent.TEACHER_OF -> if (named) i else Intent.WEEK
                Intent.DAY, Intent.PAIR -> Intent.WEEK
                else -> i
            }
        }
        val base = Meaning(
            direct, spoken, subject, type, surname, otherSurnames, group ?: dialog?.group, unknownGroup,
            subjectWord.takeIf { subject == null }, pair, week = wholeWeek && direct in WEEKLY, complete = unknown == 0 && (direct != null || surname != null || group != null),
        )
        return if (dialog == null) base.copy(intent = if (has(Word.LATER) && direct == null) Intent.NEXT else base.intent, complete = unknown == 0 && (has(Word.LATER) || base.complete))
        else {
            val m = continued(base, dialog, named)
            val follows = m !== base || group != null || goesOn || (bare && spoken != null)
            if (follows) m else m.copy(standalone = true)
        }
    }

    private fun intent(date: LocalDate?, named: Boolean, pair: Int?, wholeWeek: Boolean): Intent? = when {
        has(Word.WEATHER) -> Intent.WEATHER
        // «Осталось до каникул», «до следующей пары» – не про конец этой.
        (has(Word.LEFT) && !has(Word.VACATION, Word.EXAM, Word.NEXT, Word.NEAREST, Word.FREE) && !(has(Word.UNTIL) && (has(Word.PAIR) || named) && !has(Word.END, Word.BELL))) ||
            ((together(Word.HOW_MANY, Word.UNTIL) || together(Word.THROUGH, Word.HOW_MANY)) && has(Word.END, Word.BELL)) -> Intent.LEFT
        has(Word.BELL) -> Intent.BELLS
        has(Word.VACATION) -> Intent.VACATION
        has(Word.WEEK_TYPE) || (has(Word.WHICH) && has(Word.WEEK) && !named && !has(Word.PAIR, Word.SCHEDULE, Word.SUBJECTS)) -> Intent.WEEK_TYPE
        has(Word.EXAM) -> Intent.EXAMS
        // Окна преподавателя видны из его пар, а свои – ни при чём.
        surname != null -> Intent.TEACHER
        has(Word.WINDOW) -> Intent.WINDOWS
        (has(Word.WITHOUT) && has(Word.PAIR)) || (has(Word.FREE) && date == null) -> Intent.FREE_DAYS
        has(Word.SUBJECTS) && date == null && !has(Word.WEEK) -> Intent.SUBJECTS
        // Про пару с номером – её время, место и преподаватель разом. «Во сколько первая» и «когда кончится последняя» – про весь день.
        pair != null && !(pair == LAST_PAIR && has(Word.END)) && !(pair == 1 && (has(Word.START) || together(Word.IN, Word.HOW_MANY))) -> Intent.PAIR
        together(Word.THROUGH, Word.HOW_MANY) -> if (named) Intent.WHEN else Intent.NEXT
        // «Где следующая пара», «во сколько следующая» – в ответе о ней есть всё сразу.
        has(Word.NEXT, Word.NEAREST) && date == null && !wholeWeek && has(Word.START, Word.END, Word.WHERE, Word.ROOM, Word.WHO, Word.HOW_MANY) &&
            !has(Word.DAY) -> if (named) Intent.WHEN else Intent.NEXT
        has(Word.END) && has(Word.NOW) && date == null -> Intent.LEFT
        has(Word.END) || together(Word.UNTIL, Word.HOW_MANY) -> if (named) Intent.WHEN else Intent.END
        has(Word.START) || together(Word.IN, Word.HOW_MANY) || together(Word.SINCE, Word.HOW_MANY) -> if (named) Intent.WHEN else Intent.START
        has(Word.HOW_MANY) && has(Word.UNTIL) -> if (named) Intent.WHEN else Intent.NEXT
        has(Word.HOW_MANY) && (has(Word.PAIR) || named) && (!named || date != null || wholeWeek) -> Intent.COUNT
        has(Word.WHERE, Word.ROOM) -> Intent.ROOM
        has(Word.WHO) -> Intent.TEACHER_OF
        named -> Intent.WHEN
        wholeWeek -> Intent.WEEK
        has(Word.NEXT, Word.NEAREST) && date == null -> Intent.NEXT
        has(Word.NOW) && date == null -> Intent.NOW
        date != null || has(Word.SCHEDULE) || has(Word.PAIR) || has(Word.SUBJECTS) -> Intent.DAY
        group != null || unknownGroup != null -> Intent.DAY
        has(Word.HELP) || (words.isNotEmpty() && words.all { it == Word.FILLER } && dialog == null) -> Intent.HELP
        else -> null
    }

    /** Продолжение разговора: чего не сказано – берём из прошлого ответа. */
    private fun continued(m: Meaning, d: Dialog, named: Boolean): Meaning {
        fun same(date: LocalDate?) = m.copy(
            intent = d.intent, date = date, subject = m.subject ?: d.subject.takeIf { m.unknownSubject == null }, type = m.type ?: d.type,
            teacher = m.teacher ?: d.teacher, pair = m.pair ?: d.pair, complete = unknown == 0,
            week = m.week || (d.week && wholeWeeks),
        )
        // Сказан только день или сдвиг: «а в пятницу?», «а накануне?».
        val onlyDate = m.date != null && m.intent in setOf(Intent.DAY, Intent.WEEK) && m.group == d.group &&
            !has(Word.SCHEDULE, Word.PAIR, Word.WHAT) &&
            // После недели «а через неделю» – снова неделя, а «а в пятницу?» – уже один день.
            (if (d.intent == Intent.WEEK) m.intent == Intent.WEEK || wholeWeeks else m.intent == Intent.DAY)
        return when {
            // Самостоятельный вопрос о другой группе: пара и день прошлого ответа – не её.
            !goesOn && group != null && group?.name != d.group?.name -> m
            has(Word.LATER) && m.intent in setOf(null, Intent.DAY) && m.date == null && !named -> when {
                d.intent == Intent.WEEK || d.week -> same((d.date ?: today).plus(7, DateTimeUnit.DAY)).copy(week = d.week)
                // День не называли – листаем занятия, а не дни.
                d.date == null && d.intent in setOf(Intent.WHEN, Intent.TEACHER) -> same(null).copy(after = d.shown)
                d.date == null && d.intent in setOf(Intent.ROOM, Intent.TEACHER_OF) && (d.subject != null || d.type != null) ->
                    same(null).copy(intent = Intent.WHEN, after = d.shown)
                d.intent in DATED && d.date != null -> same(d.date.plus(1, DateTimeUnit.DAY))
                else -> m.copy(intent = Intent.NEXT, after = d.shown, complete = unknown == 0)
            }
            // Экзамены и тип недели тоже зависят от дня, но «а потом?» после них – не следующий день.
            onlyDate && (d.intent in DATED || d.intent == Intent.EXAMS || d.intent == Intent.WEEK_TYPE) -> same(m.date)
            // «а у 2бАС2?» и «а Строганов?» – тот же вопрос на тот же день о другой группе или преподавателе.
            goesOn && group != null && m.intent == Intent.DAY && m.date == null && d.intent in OF_GROUP && words.all { it in setOf(Word.FILLER, Word.IN) } ->
                same(d.date.takeIf { d.intent in DATED }).copy(teacher = null, week = d.week)
            goesOn && m.teacher != null && m.intent == Intent.TEACHER && d.intent == Intent.TEACHER && m.date == null && !m.week -> m.copy(date = d.date, week = d.week)
            // «а до скольки?» после «где Кашин завтра» – про Кашина, а не про свою группу.
            d.intent == Intent.TEACHER && d.teacher != null && !named && (m.date == null || goesOn) && !has(Word.NOW) && group == null &&
                m.intent in setOf(Intent.ROOM, Intent.START, Intent.END, Intent.COUNT, Intent.WINDOWS, Intent.PAIR) ->
                m.copy(intent = Intent.TEACHER, teacher = d.teacher, date = m.date ?: d.date ?: d.shown?.date?.takeIf { !d.week }, week = m.week || (d.week && m.date == null))
            // «а на следующей неделе?» после «сколько пар на этой».
            m.intent == Intent.WEEK && d.week && m.group == d.group && !has(Word.SCHEDULE, Word.PAIR, Word.WHAT) -> same(m.date).copy(week = true)
            // «а где?», «а кто ведёт?» – про только что показанное.
            m.intent in setOf(Intent.ROOM, Intent.TEACHER_OF) && !named && m.date == null && !has(Word.NOW) && d.intent != Intent.TEACHER ->
                if (d.shown != null) m.copy(about = d.shown, date = d.date) else m.copy(date = d.date.takeIf { !d.week && d.intent != Intent.WEEK })
            // «а физика?» после «кто ведёт матан?».
            m.intent == Intent.WHEN && named && m.date == null && !has(Word.WHEN, Word.NEXT, Word.NEAREST) && !m.week && d.intent in setOf(Intent.ROOM, Intent.TEACHER_OF) ->
                m.copy(intent = d.intent)
            // «до скольки?» после недели – по дням той же недели, а не о её понедельнике.
            m.date == null && !m.week && (d.week || d.intent == Intent.WEEK) && m.intent in setOf(Intent.START, Intent.END, Intent.COUNT, Intent.WINDOWS) ->
                m.copy(date = d.date, week = true)
            m.date == null && !m.week && (d.week || d.intent == Intent.WEEK) && m.intent == Intent.PAIR -> m
            // «до скольки?» после «что в пятницу?».
            m.date == null && !m.week && m.intent in setOf(Intent.START, Intent.END, Intent.COUNT, Intent.WINDOWS, Intent.PAIR) -> m.copy(date = d.date ?: d.shown?.date)
            else -> m
        }
    }

    private companion object {
        val PUNCTUATION = charArrayOf('.', ',', '?', '!', ';', ':', '-', '–', '—', ')', '(')
        val ORDINAL_ENDINGS = setOf("я", "ая", "ья", "й", "ой", "ей", "ьей", "ю", "ую", "ью", "е", "ое", "ье")
        val ADJECTIVE_ENDINGS = setOf("ого", "его", "ому", "ему", "ым", "им", "ом", "ем")
    }
}

internal fun monday(date: LocalDate): LocalDate = date.minus(date.dayOfWeek.isoDayNumber - 1, DateTimeUnit.DAY)
