package su.spyme.madieasy.data.model

import kotlinx.serialization.Serializable

/**
 * Субъект расписания в главном экране — то, чьё расписание сейчас смотрят.
 * Очная группа берёт данные из недельной сетки МАДИ, заочная группа и
 * преподаватель — из заочных сессий (по датам) и/или недельной сетки
 * преподавателя. Всё сводится в один пейджер день-за-днём.
 */
@Serializable
sealed interface ScheduleSubject {
    val displayName: String

    @Serializable
    data class FullTimeGroup(val id: Int, val name: String) : ScheduleSubject {
        override val displayName: String get() = name
    }

    @Serializable
    data class ExtramuralGroup(val name: String) : ScheduleSubject {
        override val displayName: String get() = name
    }

    /**
     * Преподаватель. Может присутствовать в очном (API, `fullTimeId`+
     * `fullTimeName` вида «Аббасов Э.М.») и/или заочном (`extramuralKey`
     * вида «Аббасов Эльшан Магеррам оглы (Кафедра)») источнике. `displayName`
     * — полное ФИО, если оно есть (из заочного), иначе очные инициалы.
     */
    @Serializable
    data class Teacher(
        override val displayName: String,
        val fullTimeId: Int? = null,
        val fullTimeName: String? = null,
        val extramuralKey: String? = null,
    ) : ScheduleSubject
}

/** Выбор в едином списке групп: заочная, если `fullTimeId == null`. */
data class GroupChoice(val name: String, val fullTimeId: Int?) {
    val isExtramural: Boolean get() = fullTimeId == null
}

private val SPACES = Regex("[\\s\u00A0\u1680\u2000-\u200A\u2028\u2029\u202F\u205F\u3000\uFEFF]+")

/**
 * Нормализует имя преподавателя к ключу «фамилия|инициалы», чтобы
 * сматчить очную запись «Аббасов Э.М.» и заочную «Аббасов Эльшан
 * Магеррам оглы (Кафедра)». Кафедра в скобках отбрасывается; из имени и
 * отчества берутся первые буквы (для «оглы/кызы» лишние инициалы
 * отсекаются `take(2)`). «Ё» — как «е»: madi.ru пишет «Подберёзкин», а
 * расписание — «Подберезкин».
 */
fun normalizeTeacherKey(name: String): String {
    val clean = name.substringBefore('(').trim().replace('ё', 'е').replace('Ё', 'Е')
    // Те же пробелы, что у `\s` в JS (неразрывный и прочие): хеш имени в короткой ссылке
    // общий для сайта и приложения, а `\s` Kotlin ловит только ASCII.
    val parts = clean.split(SPACES).filter { it.isNotBlank() }
    if (parts.isEmpty()) return name.trim().lowercase()
    val surname = parts[0].lowercase()
    val initials = parts.drop(1)
        .flatMap { token ->
            if (token.contains('.')) token.filter { it.isLetter() }.toList()
            else listOfNotNull(token.firstOrNull { it.isLetter() })
        }
        .map { it.lowercaseChar() }
        .take(2)
        .joinToString("")
    return "$surname|$initials"
}

/** Отбрасывает «(Кафедра …)» из заочного имени преподавателя. */
fun stripKafedra(name: String): String = name.substringBefore('(').trim().ifEmpty { name.trim() }

/**
 * Ключ сортировки списков на русском. Простое сравнение по код-пойнтам
 * уносит «Ё» (U+0401) в начало списка и разводит «1БАК» с «1бак» —
 * поэтому приводим к нижнему регистру и схлопываем «ё» в «е».
 * Соответствует `localeCompare(…, 'ru')` в webapp.
 */
fun ruSortKey(value: String): String = value.lowercase().replace('ё', 'е')

/** Объединяет очные и заочные группы в один список (заочные — id=null). */
fun mergeGroupChoices(fullTime: List<Group>, extramural: List<String>): List<GroupChoice> {
    val result = fullTime.map { GroupChoice(it.name, it.id) }.toMutableList()
    val known = fullTime.mapTo(mutableSetOf()) { it.name }
    for (name in extramural) if (name !in known) result += GroupChoice(name, null)
    return result.sortedBy { ruSortKey(it.name) }
}

/**
 * Объединяет очных и заочных преподавателей по ключу [normalizeTeacherKey].
 * Если человек есть в обоих источниках — одна запись с полным ФИО (из
 * заочного) и обоими идентификаторами. Очному без заочной записи полное
 * ФИО берётся из [fullNames] (ключ → ФИО, с madi.ru); нет там — остаётся
 * короткое из расписания.
 */
fun mergeTeachers(
    fullTime: List<Teacher>,
    extramuralKeys: List<String>,
    fullNames: Map<String, String> = emptyMap(),
): List<ScheduleSubject.Teacher> {
    val byKey = LinkedHashMap<String, ScheduleSubject.Teacher>()
    for (t in fullTime) {
        val base = normalizeTeacherKey(t.name)
        // Однофамильцы с теми же инициалами, но разными id – разные люди: не схлопываем
        // (иначе ссылка и поиск теряли одного). Заочный ключ и полное ФИО – первому:
        // чьё оно из двух, по ключу не понять.
        val namesake = byKey[base].let { it != null && it.fullTimeId != t.id }
        val key = if (namesake) "$base#${t.id}" else base
        byKey[key] = ScheduleSubject.Teacher(
            displayName = (if (namesake) null else fullNames[base]) ?: t.name, fullTimeId = t.id, fullTimeName = t.name
        )
    }
    for (raw in extramuralKeys) {
        val key = normalizeTeacherKey(raw)
        val existing = byKey[key]
        // В заголовке экрана и в аналитике — ФИО без кафедры в скобках;
        // сам ключ (`extramuralKey`) остаётся сырым, по нему ищем пары.
        val displayName = stripKafedra(raw)
        byKey[key] = existing?.copy(displayName = displayName, extramuralKey = raw)
            ?: ScheduleSubject.Teacher(displayName = displayName, extramuralKey = raw)
    }
    return byKey.values.sortedBy { ruSortKey(it.displayName) }
}

/**
 * Преподаватель из [merged] по имени с карточки пары: у очной пары оно
 * короткое («Колчин А.В.»), у заочной — полное и с кафедрой. Сверяем по
 * [normalizeTeacherKey], как и при объединении списков.
 */
fun findTeacher(merged: List<ScheduleSubject.Teacher>, name: String): ScheduleSubject.Teacher? {
    val key = normalizeTeacherKey(name)
    // Однофамильцев по имени с карточки не различить (id там нет) – null, и вызывающий
    // откроет поиск по имени, где видны оба, а не расписание первого попавшегося.
    return merged.filter { normalizeTeacherKey(it.displayName) == key }.singleOrNull()
}
