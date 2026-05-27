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

    /** Re-fetch the calendar for the currently cached selection. */
    suspend fun refreshCachedCalendar(): AcademicCalendar? {
        val cached = getCachedCalendar() ?: return null
        return loadCalendar(cached.selection)
    }

    /**
     * Tries to detect calendar params from the group name and load the calendar.
     * Returns true on success.
     */
    suspend fun tryAutoSetup(groupName: String): Boolean {
        val info = GroupNameParser.parse(groupName) ?: run {
            println("MadiAutoSetup[calendar]: parse_name failed for '$groupName'")
            return false
        }
        println("MadiAutoSetup[calendar]: parsed level=${info.level.id} form=${info.form} course=${info.course} specialty=${info.specialtyCode}")

        val selectorsHtml = api.getCalendarSelectorsHtml(info.level.id)
        val selectors = CalendarParser.parseSelectors(selectorsHtml)
        println("MadiAutoSetup[calendar]: selectors years=${selectors.years.size} forms=${selectors.forms.size} specs=${selectors.specialties.size} courses=${selectors.courses.size}")

        val yearId = selectors.years.firstOrNull()?.id ?: run {
            println("MadiAutoSetup[calendar]: no_years")
            return false
        }

        val formId = selectors.forms.firstOrNull { it == info.form }?.id
            ?: selectors.forms.firstOrNull()?.id
            ?: run {
                println("MadiAutoSetup[calendar]: no_form (need=${info.form} have=${selectors.forms})")
                return false
            }

        val specialty = selectors.specialties.firstOrNull { spec ->
            val code = GroupNameParser.extractSpecialtyCode(spec.displayName)
            code == info.specialtyCode
        } ?: run {
            println("MadiAutoSetup[calendar]: no_specialty (need=${info.specialtyCode} have=${selectors.specialties.map { GroupNameParser.extractSpecialtyCode(it.displayName) }})")
            return false
        }

        val courseNo = selectors.courses.firstOrNull { it == info.course }
            ?: selectors.courses.firstOrNull()
            ?: run {
                println("MadiAutoSetup[calendar]: no_course (need=${info.course} have=${selectors.courses})")
                return false
            }

        val selection = CalendarSelection(
            levelId = info.level.id,
            yearId = yearId,
            formId = formId,
            specialtyId = specialty.id,
            courseNo = courseNo
        )
        val loaded = loadCalendar(selection) != null
        println("MadiAutoSetup[calendar]: load_calendar -> $loaded for selection=$selection")
        return loaded
    }
}
