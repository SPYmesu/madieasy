package su.spyme.madieasy.data.model

import kotlinx.datetime.LocalDate
import su.spyme.madieasy.data.parser.GroupNameParser

sealed class YearTransitionPrompt {
    /** Учебный год кончился — предлагаем перейти на ту же группу следующего курса. */
    data class NextCourse(
        val currentGroup: Group,
        val nextGroup: Group,
        val academicYear: String
    ) : YearTransitionPrompt()

    /** Следующего курса нет — поздравляем с выпуском. */
    data class Graduation(
        val currentGroup: Group,
        val academicYear: String
    ) : YearTransitionPrompt()
}

object YearTransitionDetector {

    /**
     * Если учебный год из [calendar] закончился (последняя дата окончания
     * учебной активности уже в прошлом) и пользователь ещё не закрывал
     * подсказку для этого года — возвращает подсказку. Иначе null.
     */
    fun detect(
        today: LocalDate,
        currentGroup: Group?,
        calendar: AcademicCalendar?,
        allGroups: List<Group>,
        lastSeenYear: String?
    ): YearTransitionPrompt? {
        // Без списка групп следующий курс не найти, а выпускной поздравлять рано.
        if (currentGroup == null || calendar == null || allGroups.isEmpty()) return null
        if (calendar.meta.year.isNotEmpty() && calendar.meta.year == lastSeenYear) return null

        // Берём самую позднюю дату окончания среди «учебных» активностей
        // (теория, экзамены, практика). Каникулы намеренно не учитываем —
        // иначе подсказка вылезала бы прямо посреди каникул, когда часть
        // занятий ещё впереди.
        val lastStudyEnd = calendar.semesters
            .flatMap { it.activities }
            .filter { it.type != ActivityType.VACATION && it.type != ActivityType.SEMESTER_START }
            .mapNotNull { it.end ?: it.start }
            .maxOrNull() ?: return null

        if (today <= lastStudyEnd) return null

        val info = GroupNameParser.parse(currentGroup.name) ?: return null
        // Имя следующей группы: заменяем ведущий номер курса на +1.
        val nextName = currentGroup.name.replaceFirst(
            Regex("^${info.course}"),
            (info.course + 1).toString()
        )
        val nextGroup = allGroups.firstOrNull { it.name == nextName }

        return if (nextGroup != null) {
            YearTransitionPrompt.NextCourse(
                currentGroup = currentGroup,
                nextGroup = nextGroup,
                academicYear = calendar.meta.year
            )
        } else {
            YearTransitionPrompt.Graduation(
                currentGroup = currentGroup,
                academicYear = calendar.meta.year
            )
        }
    }
}
