package su.spyme.madieasy.data.parser

import su.spyme.madieasy.data.model.EducationLevel
import su.spyme.madieasy.data.model.StudyForm

data class GroupNameInfo(
    val course: Int,
    val form: StudyForm,
    val level: EducationLevel,
    val specialtyCode: String
)

object GroupNameParser {
    /**
     * Parses group names like "1бИТСн3", "1ВбАСУн", "3А1", "1мАТО":
     *  - leading digits → course number
     *  - optional "В" → evening study form
     *  - first letter:
     *      'б' or 'п' → bachelor
     *      'м'        → master
     *      uppercase  → specialist
     *  - the remainder until trailing digits/whitespace is the specialty code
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

        // Strip trailing digits and surrounding whitespace, then drop any
        // internal whitespace from the spacer-padded MADI codes (e.g. "КМ   1").
        val code = rest
            .replace(Regex("\\s*\\d*\\s*$"), "")
            .replace(Regex("\\s+"), "")

        if (code.isEmpty()) return null

        val form = if (isEvening) StudyForm.EVENING else StudyForm.DAY
        return GroupNameInfo(course = course, form = form, level = level, specialtyCode = code)
    }

    /**
     * Specialty option text from MADI looks like:
     *   "Ст. 3++ - бИТСн - Информационные системы и технологии  ... (090302н)"
     * Returns the bare code ("бИТСн") for matching against parsed group code.
     */
    fun extractSpecialtyCode(specialtyDisplay: String): String? {
        val parts = specialtyDisplay.split(" - ")
        if (parts.size < 2) return null
        return parts[1].trim().ifEmpty { null }
    }
}
