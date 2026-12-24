package su.spyme.madieasy.data.repository

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString
import su.spyme.madieasy.data.model.*
import su.spyme.madieasy.data.network.MadiApi
import su.spyme.madieasy.data.network.ReserveApi
import su.spyme.madieasy.data.network.madiOrReserve
import su.spyme.madieasy.data.parser.CalendarParser
import su.spyme.madieasy.data.parser.GroupNameParser

class CalendarRepository(
    private val api: MadiApi,
    private val dataStore: DataStore<Preferences>,
    private val reserve: ReserveApi? = null,
) {
    companion object {
        private val CACHED_CALENDAR = stringPreferencesKey("cached_calendar")
    }

    suspend fun getEducationLevels(): List<EducationLevel> =
        reserve.madiOrReserve({ calendarLevels() }) { CalendarParser.parseEducationLevels(api.getCalendarLevelsHtml()) }

    suspend fun getSelectors(levelId: Int): CalendarSelectors =
        reserve.madiOrReserve({ calendarSelectors(levelId) }) { CalendarParser.parseSelectors(api.getCalendarSelectorsHtml(levelId)) }

    private suspend fun requestCalendar(selection: CalendarSelection): AcademicCalendar? =
        reserve.madiOrReserve({ calendar(selection) }) {
            CalendarParser.parseCalendar(
                api.getCalendarHtml(
                    levelId = selection.levelId,
                    yearId = selection.yearId,
                    formId = selection.formId,
                    specialtyId = selection.specialtyId,
                    courseNo = selection.courseNo
                )
            )
        }

    suspend fun loadCalendar(selection: CalendarSelection): AcademicCalendar? {
        val calendar = requestCalendar(selection) ?: return null
        val cached = CachedCalendar(
            selection = selection,
            calendar = calendar,
            cachedAt = kotlinx.datetime.Clock.System.now().toEpochMilliseconds()
        )
        dataStore.edit { it[CACHED_CALENDAR] = repoJson.encodeToString(cached) }
        return calendar
    }

    val cachedCalendarFlow: Flow<CachedCalendar?> = dataStore.data.map { it.decode<CachedCalendar>(CACHED_CALENDAR) }

    suspend fun getCachedCalendar(): CachedCalendar? = cachedCalendarFlow.first()

    suspend fun clearCache() {
        dataStore.edit { it.remove(CACHED_CALENDAR) }
    }

    /** Перезагружает календарь для текущей сохранённой выборки. */
    suspend fun refreshCachedCalendar(): AcademicCalendar? {
        val cached = getCachedCalendar() ?: return null
        return loadCalendar(cached.selection)
    }

    /**
     * Пробует автоматически определить параметры календаря по имени
     * группы и сразу загрузить календарь. Возвращает true, если
     * получилось.
     */
    suspend fun tryAutoSetup(groupName: String): Boolean =
        findGroupCalendar(groupName, ::getSelectors) { runCatching { loadCalendar(it) }.getOrNull() } != null

    /** График группы [groupName] для временного просмотра: сохранённый график своей группы не меняет. */
    suspend fun findCalendar(groupName: String): AcademicCalendar? {
        var found: AcademicCalendar? = null
        findGroupCalendar(groupName, ::getSelectors) { runCatching { requestCalendar(it) }.getOrNull().also { c -> found = c } }
        return found
    }
}

/**
 * Подбирает график учебного процесса по имени группы: уровень, форма,
 * специальность и курс — из имени, год — свежий или предыдущий. Общая
 * для автонастройки в приложении и для бота на сервере. [load]
 * возвращает `null`, если на такую выборку графика нет.
 */
suspend fun findGroupCalendar(
    groupName: String,
    selectors: suspend (levelId: Int) -> CalendarSelectors,
    load: suspend (CalendarSelection) -> AcademicCalendar?,
): CalendarSelection? {
    val info = GroupNameParser.parse(groupName) ?: return null
    val options = selectors(info.level.id)
    if (options.years.isEmpty()) return null

    val formId = info.pickFormId(options.forms) ?: return null
    val specialties = info.pickSpecialties(options.specialties).ifEmpty { return null }

    val courseNo = options.courses.firstOrNull { it == info.course }
        ?: options.courses.firstOrNull()
        ?: return null

    // У МАДИ годы идут по убыванию — самый свежий первым. Часто
    // на самый новый год возвращается пустая страница (данных там
    // ещё нет), поэтому берём предыдущий. Глубже одного года не
    // отступаем — график позапрошлого года выглядит как настоящий,
    // и отличить его в интерфейсе нельзя.
    for (year in options.years.take(2)) for (specialty in specialties) {
        val selection = CalendarSelection(
            levelId = info.level.id,
            yearId = year.id,
            formId = formId,
            specialtyId = specialty.id,
            courseNo = courseNo
        )
        if (load(selection) != null) return selection
    }
    return null
}
