package su.spyme.madieasy.data.repository

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import su.spyme.madieasy.data.model.*
import su.spyme.madieasy.data.network.MadiApi
import su.spyme.madieasy.data.parser.CalendarParser
import su.spyme.madieasy.data.parser.GroupNameParser

class CalendarRepository(
    private val api: MadiApi,
    private val dataStore: DataStore<Preferences>
) {
    companion object {
        private val CACHED_CALENDAR = stringPreferencesKey("cached_calendar")
    }

    private val json = Json { ignoreUnknownKeys = true }

    suspend fun getEducationLevels(): List<EducationLevel> {
        val html = api.getCalendarLevelsHtml()
        return CalendarParser.parseEducationLevels(html)
    }

    suspend fun getSelectors(levelId: Int): CalendarSelectors {
        val html = api.getCalendarSelectorsHtml(levelId)
        return CalendarParser.parseSelectors(html)
    }

    suspend fun loadCalendar(selection: CalendarSelection): AcademicCalendar? {
        val html = api.getCalendarHtml(
            levelId = selection.levelId,
            yearId = selection.yearId,
            formId = selection.formId,
            specialtyId = selection.specialtyId,
            courseNo = selection.courseNo
        )
        val calendar = CalendarParser.parseCalendar(html) ?: return null
        val cached = CachedCalendar(
            selection = selection,
            calendar = calendar,
            cachedAt = kotlinx.datetime.Clock.System.now().toEpochMilliseconds()
        )
        dataStore.edit { it[CACHED_CALENDAR] = json.encodeToString(cached) }
        return calendar
    }

    val cachedCalendarFlow: Flow<CachedCalendar?> = dataStore.data.map { prefs ->
        val raw = prefs[CACHED_CALENDAR] ?: return@map null
        runCatching { json.decodeFromString<CachedCalendar>(raw) }.getOrNull()
    }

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
    suspend fun tryAutoSetup(groupName: String): Boolean {
        val info = GroupNameParser.parse(groupName) ?: return false
        val selectorsHtml = api.getCalendarSelectorsHtml(info.level.id)
        val selectors = CalendarParser.parseSelectors(selectorsHtml)
        if (selectors.years.isEmpty()) return false

        val formId = selectors.forms.firstOrNull { it == info.form }?.id
            ?: selectors.forms.firstOrNull()?.id
            ?: return false

        val specialty = selectors.specialties.firstOrNull { spec ->
            GroupNameParser.extractSpecialtyCode(spec.displayName) == info.specialtyCode
        } ?: return false

        val courseNo = selectors.courses.firstOrNull { it == info.course }
            ?: selectors.courses.firstOrNull()
            ?: return false

        // У МАДИ годы идут по убыванию — самый свежий первым. Часто
        // на самый новый год возвращается пустая страница (данных там
        // ещё нет), поэтому берём предыдущий. Глубже одного года не
        // отступаем — график позапрошлого года выглядит как настоящий,
        // и отличить его в интерфейсе нельзя.
        for (year in selectors.years.take(2)) {
            val selection = CalendarSelection(
                levelId = info.level.id,
                yearId = year.id,
                formId = formId,
                specialtyId = specialty.id,
                courseNo = courseNo
            )
            if (runCatching { loadCalendar(selection) }.getOrNull() != null) return true
        }
        return false
    }
}
