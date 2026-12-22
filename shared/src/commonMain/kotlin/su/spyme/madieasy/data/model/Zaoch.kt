package su.spyme.madieasy.data.model

import kotlinx.datetime.LocalDate
import kotlinx.serialization.Serializable

/**
 * Заочное расписание МАДИ. Данные заперты внутри Google Apps Script
 * (год→период→ключ→таблица через приватный RPC), поэтому снимаются
 * браузером-скрапером (tools/zaoch-scraper) в статические JSON, которые
 * сервер отдаёт из `/assets/generated/zaoch/` (index.json и файлы секций).
 *
 * Секции (task_id исходного эндпоинта):
 *  - 17 — занятия групп, 18 — зачётно-экзаменационные сессии групп,
 *  - 15 — занятия преподавателей, 16 — сессии преподавателей.
 * Период: "1" — осенний семестр + осенняя установочная, "2" — весенний.
 */
@Serializable
data class ZaochIndex(
    /** Учебный год вида «2025 - 2026»; в старых индексах — единственный на все секции. */
    val year: String? = null,
    val sections: Map<String, ZaochSectionInfo> = emptyMap()
) {
    /**
     * Секция снята за прошлый учебный год: МАДИ ещё не выложил новый, и
     * показывать её пары как актуальные нельзя. Год неизвестен — не прошлый.
     */
    fun isStale(section: String, today: LocalDate): Boolean {
        val raw = sections[section]?.year ?: year ?: return false
        val start = Regex("""\d{4}""").find(raw)?.value?.toInt() ?: return false
        return start < academicYearStart(today)
    }

    /**
     * Уникальные ключи секций по обоим периодам, по алфавиту. Ключ может быть только в
     * сессионной секции, поэтому к основной добавляются неустаревшие остальные. Основная –
     * всегда: пока новый год не выложен, список выбора не пустеет.
     */
    fun keysOf(sectionIds: List<String>, today: LocalDate): List<String> =
        sectionIds.filterIndexed { i, s -> i == 0 || !isStale(s, today) }
            .flatMap { sections[it]?.periods?.values?.flatten().orEmpty() }
            .distinct()
            .sortedBy { ruSortKey(it) }
}

@Serializable
data class ZaochSectionInfo(
    /** Учебный год, за который снята секция. */
    val year: String? = null,
    /** period → список ключей (групп или преподавателей). */
    val periods: Map<String, List<String>> = emptyMap()
)

/** Год начала учебного года, в который попадает дата: новый идёт с 1 сентября. */
fun academicYearStart(date: LocalDate): Int =
    if (date.monthNumber >= 9) date.year else date.year - 1

/**
 * Таблица расписания: первая строка — заголовки колонок
 * (`Дата, Время, Дисциплина, Преподаватель, Аудитория`), остальные —
 * данные. Колонка 0 — «раздел» (день недели с датой), по её смене
 * рисуется группирующий заголовок.
 */
typealias ZaochTable = List<List<String>>

/**
 * Одна заочная пара, привязанная к конкретной дате (в отличие от очной
 * недельной сетки). `who` — преподаватель (в секциях групп 17/18) или
 * группы (в секциях преподавателей 15/16).
 */
data class ZaochLesson(
    val date: LocalDate,
    val time: String,
    val subject: String,
    val who: String,
    val room: String,
    /** true для сессий/экзаменов (секции 18/16), false для занятий (17/15). */
    val isExam: Boolean = false,
)

private val ruDateRegex = Regex("""(\d{2})\.(\d{2})\.(\d{4})""")

/** Достаёт дату вида `22.09.2025` из строки-раздела («Понедельник, 22.09.2025»). */
fun parseZaochDate(raw: String?): LocalDate? {
    val m = ruDateRegex.find(raw ?: return null) ?: return null
    val (d, mo, y) = m.destructured
    return runCatching { LocalDate(y.toInt(), mo.toInt(), d.toInt()) }.getOrNull()
}

/**
 * Разбирает сырую [ZaochTable] (строка 0 — заголовки) в список пар с датами.
 * Колонки: 0 — день+дата, 1 — время, 2 — дисциплина, 3 — препод/группа,
 * 4 — аудитория (у преподавателей 5-я колонка «форма обучения» игнорируется).
 */
fun parseZaochLessons(table: ZaochTable, isExam: Boolean = false): List<ZaochLesson> =
    table.drop(1).mapNotNull { row ->
        val date = parseZaochDate(row.getOrNull(0)) ?: return@mapNotNull null
        ZaochLesson(
            date = date,
            time = row.getOrNull(1).orEmpty().trim(),
            subject = row.getOrNull(2).orEmpty().trim(),
            who = row.getOrNull(3).orEmpty().trim(),
            room = row.getOrNull(4).orEmpty().trim(),
            isExam = isExam,
        )
    }
