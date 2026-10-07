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
        compact(name).contains(compact(variant)) || initialsMatch(name, variant)
    }
}

private fun compact(s: String): String =
    s.lowercase().replace('ё', 'е').filterNot { it.isWhitespace() || it == '.' || it == '-' }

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
private fun latinToCyrillic(s: String): String = s.lowercase().map { c ->
    val i = LATIN.indexOf(c)
    if (i >= 0) CYRILLIC[i] else c
}.joinToString("")
