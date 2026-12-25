package su.spyme.madieasy.data.model

/**
 * Подходит ли [name] (группа, преподаватель) под [query] в поисковых списках.
 * Студенты пишут как привыкли, поэтому не важны:
 * - регистр, «ё» и «е», пробелы, точки и дефисы («2 бивт1» → «2бИВТ1»);
 * - раскладка: «2,bdn1», набранное латиницей, ищется как «2бвт1»;
 * - полное имя вместо инициалов: «Фурсов Сергей» находит «Фурсов С.Б.».
 * Зеркало — `searchMatches` в webapp/js/subject.js.
 */
fun searchMatches(name: String, query: String): Boolean {
    val q = query.trim()
    if (q.isEmpty()) return true
    return listOf(q, latinToCyrillic(q)).distinct().any { variant ->
        normalizeRoom(name).contains(normalizeRoom(variant)) || initialsMatch(name, variant)
    }
}

private fun words(s: String): List<String> =
    s.lowercase().replace('ё', 'е').split(Regex("[\\s.]+")).filter { it.isNotEmpty() }

/** «фурсов сергей» ↔ «Фурсов С.Б.»: слово запроса — начало слова имени или слово начинается с инициала. */
private fun initialsMatch(name: String, query: String): Boolean {
    val n = words(name)
    val w = words(query)
    if (w.size < 2 || w.size > n.size) return false
    return w.indices.all { i -> n[i].startsWith(w[i]) || (n[i].length == 1 && w[i].startsWith(n[i])) }
}

private const val LATIN = "qwertyuiop[]asdfghjkl;'zxcvbnm,.`"
private const val CYRILLIC = "йцукенгшщзхъфывапролджэячсмитьбюё"

/** Текст, набранный в английской раскладке вместо русской, — обратно в кириллицу. */
fun latinToCyrillic(s: String): String = s.lowercase().map { c ->
    val i = LATIN.indexOf(c)
    if (i >= 0) CYRILLIC[i] else c
}.joinToString("")

/**
 * Преподаватели под запрос ассистента (Gemini, бот). Широкий [searchMatches] сужается по шагам, пока остаётся
 * хоть кто-то: по фамилии, а не отчеству («Иванов» – не «Иванович»), фамилия целиком
 * («Иванов» раньше «Ивановой»), точное ФИО,
 * преподаватели из расписания своей группы [ownTeachers] (однофамильцы с другой кафедры).
 */
fun matchTeachers(
    all: List<ScheduleSubject.Teacher>,
    query: String,
    ownTeachers: List<String> = emptyList(),
): List<ScheduleSubject.Teacher> {
    val q = query.trim()
    fun surname(s: String) = s.trim().substringBefore(' ').lowercase().replace('ё', 'е')
    val own = ownTeachers.flatMap { it.split(',') }.map { it.trim() }.filter { it.isNotEmpty() }
    return all.filter { searchMatches(it.displayName, q) }
        .narrow { surname(it.displayName).startsWith(surname(q)) }
        .narrow { surname(it.displayName) == surname(q) }
        .narrow { it.displayName.equals(q, ignoreCase = true) }
        .narrow { t -> own.any { searchMatches(t.displayName, it) } }
}

private fun <T> List<T>.narrow(keep: (T) -> Boolean): List<T> = filter(keep).ifEmpty { this }
