package su.spyme.madieasy.assistant

import android.app.PendingIntent
import android.content.Intent
import androidx.annotation.RequiresApi
import androidx.appfunctions.AppFunctionDeclaration
import androidx.appfunctions.AppFunctionElementNotFoundException
import androidx.appfunctions.AppFunctionInvalidArgumentException
import androidx.appfunctions.AppFunctionSerializable
import androidx.appfunctions.AppFunctionService
import androidx.appfunctions.AppFunctionServiceEntryPoint
import androidx.core.net.toUri
import io.ktor.http.encodeURLParameter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.datetime.Clock
import kotlinx.datetime.Instant
import kotlinx.datetime.toInstant
import kotlinx.datetime.toJavaLocalDate
import kotlinx.datetime.toJavaLocalDateTime
import kotlinx.datetime.toKotlinLocalDate
import kotlinx.datetime.toKotlinLocalDateTime
import kotlinx.datetime.toLocalDateTime
import su.spyme.madieasy.MainActivity
import su.spyme.madieasy.data.model.MadiTimeZone
import su.spyme.madieasy.data.model.ScheduleSubject
import su.spyme.madieasy.data.model.madiToday
import su.spyme.madieasy.data.model.searchMatches
import su.spyme.madieasy.data.repository.loadAllTeachers
import su.spyme.madieasy.di.AppDependencies
import su.spyme.madieasy.widget.WidgetInput
import su.spyme.madieasy.widget.WidgetLesson
import su.spyme.madieasy.widget.loadWidgetInput
import java.time.LocalDate
import java.time.LocalDateTime

// Функции приложения для системного ассистента (Gemini на Android 16+). KDoc
// на английском – это описание для модели: KSP кладёт его в метаданные функций.
// Время везде московское (MadiTimeZone), как в самом расписании.

/** A class (lesson) from the timetable of the user's student group. */
@AppFunctionSerializable(isDescribedByKDoc = true)
data class AssistantLesson(
    /** Start of the lesson, Moscow local time. */
    val start: LocalDateTime,
    /** End of the lesson, Moscow local time. */
    val end: LocalDateTime,
    /** Subject name in Russian, as in the timetable. */
    val subject: String,
    /** Room as in the timetable, for example "214" or "1-214"; empty if not set. Accepted by openRoute. */
    val room: String,
    /** Teacher name; empty if not set. */
    val teacher: String,
    /** True if the lesson is already in progress at the requested moment. */
    val isOngoing: Boolean,
)

/** Timetable of the user's student group for one date. */
@AppFunctionSerializable(isDescribedByKDoc = true)
data class AssistantDay(
    /** The date. */
    val date: LocalDate,
    /** Lessons of the date in chronological order; empty if there are none. */
    val lessons: List<AssistantLesson>,
    /** Why the day has no regular lessons (vacation, exam session, holiday, all-day event) in the app language; empty otherwise. */
    val note: String,
)

@RequiresApi(36)
@AppFunctionServiceEntryPoint(
    serviceName = "MadiAppFunctionService",
    appFunctionXmlFileName = "madi_app_function_service",
)
abstract class BaseMadiAppFunctionService : AppFunctionService() {

    /**
     * Gets the lesson of the user's student group that is in progress at the given moment, or the
     * nearest one after it if none is in progress then (searches up to two weeks ahead).
     *
     * @param dateTime Moscow local date and time to check, for example tomorrow at 13:00. Omit for now.
     * @return The lesson; isOngoing tells whether it is in progress at that moment.
     */
    @AppFunctionDeclaration(isDescribedByKDoc = true)
    suspend fun getLessonAt(dateTime: LocalDateTime? = null): AssistantLesson = withContext(Dispatchers.IO) {
        val at = dateTime?.toKotlinLocalDateTime()?.toInstant(MadiTimeZone) ?: Clock.System.now()
        scheduleInput().lessonAt(at)?.toAssistant(at) ?: throw noLessons()
    }

    /**
     * Gets the next lesson of the user's student group that has not started yet. A lesson that is
     * in progress right now is skipped.
     *
     * @return The next lesson, possibly on a later date.
     */
    @AppFunctionDeclaration(isDescribedByKDoc = true)
    suspend fun getNextLesson(): AssistantLesson = withContext(Dispatchers.IO) {
        val now = Clock.System.now()
        scheduleInput().nextLesson(now)?.toAssistant(now) ?: throw noLessons()
    }

    /**
     * Gets all lessons of the user's student group on a date.
     *
     * @param date The date. Omit for today.
     * @return The lessons of that date, or a note why there are none.
     */
    @AppFunctionDeclaration(isDescribedByKDoc = true)
    suspend fun getDaySchedule(date: LocalDate? = null): AssistantDay = withContext(Dispatchers.IO) {
        val day = date?.toKotlinLocalDate() ?: madiToday()
        val now = Clock.System.now()
        val entry = scheduleInput().dayAt(day)
        AssistantDay(
            date = day.toJavaLocalDate(),
            lessons = entry.lessons.map { it.toAssistant(now) },
            note = listOfNotNull(entry.message, entry.detail).joinToString(": "),
        )
    }

    /**
     * Opens the indoor navigator of the MADI university buildings with a walking route between rooms.
     *
     * @param toRoom Destination room as in the timetable, for example "214" or "1-214".
     * @param fromRoom Starting room. Omit to let the user choose it in the app.
     * @return Opens the route screen in the app.
     */
    @AppFunctionDeclaration(isDescribedByKDoc = true)
    fun openRoute(toRoom: String, fromRoom: String? = null): PendingIntent {
        if (toRoom.isBlank()) throw AppFunctionInvalidArgumentException("Destination room is empty.")
        val query = listOfNotNull(
            fromRoom?.takeIf { it.isNotBlank() }?.let { "from=" + it.trim().encodeURLParameter() },
            "to=" + toRoom.trim().encodeURLParameter(),
        )
        return openLink("https://madieasy.ru/?" + query.joinToString("&"))
    }

    /**
     * Opens the timetable of a MADI university teacher.
     *
     * @param teacherName Teacher's surname in Russian in the nominative case, optionally with the
     *   first name or initials, for example "Иванов" or "Иванов И.И.".
     * @return Opens the teacher's timetable screen in the app.
     */
    @AppFunctionDeclaration(isDescribedByKDoc = true)
    suspend fun openTeacherSchedule(teacherName: String): PendingIntent = withContext(Dispatchers.IO) {
        if (teacherName.isBlank()) throw AppFunctionInvalidArgumentException("Teacher name is empty.")
        val all = runCatching { loadAllTeachers(AppDependencies.teacherRepository, AppDependencies.zaochRepository) }
            .getOrElse { throw AppFunctionElementNotFoundException("Teacher list is unavailable, check the connection.") }
        val own = loadWidgetInput().schedule?.days.orEmpty().flatMap { day -> day.lessons.map { it.teacher } }
        val found = matchTeachers(all, teacherName, own)
        val teacher = when (found.size) {
            0 -> throw AppFunctionElementNotFoundException("No teacher matches \"$teacherName\".")
            1 -> found.single()
            else -> throw AppFunctionInvalidArgumentException(
                "Several teachers match \"$teacherName\": " + found.take(5).joinToString("; ") { it.displayName }
            )
        }
        // Преподаватель уже найден: адрес мостика с именами (parseBridgeHash), а не короткая
        // ссылка – той пришлось бы заново грузить справочник.
        openLink(buildString {
            append("https://madieasy.ru/#/settings/teacher/").append(teacher.fullTimeId?.toString() ?: "_")
            append("?name=").append(teacher.displayName.encodeURLParameter())
            teacher.fullTimeName?.let { append("&ftName=").append(it.encodeURLParameter()) }
            teacher.extramuralKey?.let { append("&exKey=").append(it.encodeURLParameter()) }
        })
    }

    private suspend fun scheduleInput(): WidgetInput =
        loadWidgetInput().takeIf { it.schedule != null }
            ?: throw AppFunctionElementNotFoundException("No student group is selected in MadiEasy yet.")

    private fun noLessons() = AppFunctionElementNotFoundException("No lessons in the next two weeks.")

    // Явный интент на MainActivity: та же ссылка madieasy.ru, что из мессенджера (parseAppLink).
    private fun openLink(url: String): PendingIntent = PendingIntent.getActivity(
        this, 0, Intent(Intent.ACTION_VIEW, url.toUri(), this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
    )
}

private fun WidgetLesson.toAssistant(at: Instant) = AssistantLesson(
    start = Instant.fromEpochMilliseconds(startAt).toLocalDateTime(MadiTimeZone).toJavaLocalDateTime(),
    end = Instant.fromEpochMilliseconds(endAt).toLocalDateTime(MadiTimeZone).toJavaLocalDateTime(),
    subject = subject,
    room = room,
    teacher = teacher,
    isOngoing = at.toEpochMilliseconds() in startAt until endAt,
)

/**
 * Преподаватели под запрос ассистента. Широкий [searchMatches] сужается по шагам, пока остаётся
 * хоть кто-то: по фамилии, а не отчеству («Иванов» – не «Иванович»), фамилия целиком
 * («Иванов» раньше «Ивановой»), точное ФИО,
 * преподаватели из расписания своей группы [ownTeachers] (однофамильцы с другой кафедры).
 */
internal fun matchTeachers(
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
