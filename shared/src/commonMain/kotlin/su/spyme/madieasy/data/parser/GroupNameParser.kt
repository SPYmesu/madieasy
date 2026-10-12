package su.spyme.madieasy.data.parser

import su.spyme.madieasy.data.model.EducationLevel
import su.spyme.madieasy.data.model.SpecialtyOption
import su.spyme.madieasy.data.model.StudyForm

data class GroupNameInfo(
    val course: Int,
    val form: StudyForm,
    val level: EducationLevel,
    val specialtyCode: String
) {
    /** Форма обучения группы, если МАДИ её предлагает, иначе первая из предложенных. */
    internal fun pickFormId(forms: List<StudyForm>): Int? =
        (forms.firstOrNull { it == form } ?: forms.firstOrNull())?.id

    /**
     * Специальности, чей код совпал с кодом из имени группы. Под одним кодом
     * у МАДИ бывает несколько программ («бУТП» — 2303015 и 2303016), и график
     * на год издан только у одной, поэтому перебирать надо все.
     */
    internal fun pickSpecialties(specialties: List<SpecialtyOption>): List<SpecialtyOption> =
        specialties.filter { GroupNameParser.extractSpecialtyCode(it.displayName) == specialtyCode }
}

object GroupNameParser {
    /**
     * Разбирает имя группы вроде «1бИТСн3», «1ВбАСУн», «3А1», «1мАТО»:
     *  - первые цифры — номер курса;
     *  - буква «В» (если есть) — вечерняя форма обучения;
     *  - первая буква после неё определяет уровень:
     *      'б' или 'п' → бакалавр,
     *      'м'         → магистр,
     *      заглавная   → специалитет;
     *  - всё, что между уровнем и хвостовыми цифрами/пробелами, — это
     *    код специальности.
     */
    fun parse(name: String): GroupNameInfo? {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return null

        val courseMatch = Regex("^(\\d+)").find(trimmed) ?: return null
        val course = courseMatch.value.toIntOrNull() ?: return null
        var rest = trimmed.substring(courseMatch.range.last + 1).trimStart()

        val isEvening = rest.startsWith("В")
        if (isEvening) rest = rest.drop(1).trimStart()
        if (rest.isEmpty()) return null

        val first = rest[0]
        val level = when (first) {
            'б', 'п' -> EducationLevel.BACHELOR
            'м' -> EducationLevel.MASTER
            else -> EducationLevel.SPECIALIST
        }

        // Срезаем хвостовые цифры и пробелы вокруг, а потом убираем
        // пробелы и внутри кода — у МАДИ они встречаются как
        // выравнивание (например, «КМ   1»).
        val code = rest
            .replace(Regex("\\s*\\d*\\s*$"), "")
            .replace(Regex("\\s+"), "")

        if (code.isEmpty()) return null

        val form = if (isEvening) StudyForm.EVENING else StudyForm.DAY
        return GroupNameInfo(course = course, form = form, level = level, specialtyCode = code)
    }

    /**
     * Текст специальности у МАДИ приходит в виде:
     *   «Ст. 3++ - бИТСн - Информационные системы и технологии ... (090302н)»
     * Возвращает только код («бИТСн») — его потом сверяем с кодом из
     * имени группы, чтобы найти подходящий учебный план.
     */
    fun extractSpecialtyCode(specialtyDisplay: String): String? {
        val parts = specialtyDisplay.split(" - ")
        if (parts.size < 2) return null
        return parts[1].trim().ifEmpty { null }
    }
}
