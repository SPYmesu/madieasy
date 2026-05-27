package su.spyme.madieasy.data.repository

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.datetime.Clock
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import su.spyme.madieasy.data.model.*
import su.spyme.madieasy.data.network.MadiApi
import su.spyme.madieasy.data.parser.CurriculumParser
import su.spyme.madieasy.data.parser.GroupNameParser

class CurriculumRepository(
    private val api: MadiApi,
    private val dataStore: DataStore<Preferences>
) {
    companion object {
        private val CACHED_CURRICULUM = stringPreferencesKey("cached_curriculum")
    }

    private val json = Json { ignoreUnknownKeys = true }

    suspend fun getEducationLevels(): List<EducationLevel> {
        val html = api.getCurriculumLevelsHtml()
        // Reuse the same parser as calendar (HTML structure is identical)
        return su.spyme.madieasy.data.parser.CalendarParser.parseEducationLevels(html)
    }

    suspend fun getSelectors(levelId: Int): CurriculumSelectors {
        val html = api.getCurriculumSelectorsHtml(levelId)
        return CurriculumParser.parseSelectors(html)
    }

    suspend fun loadCurriculum(selection: CurriculumSelection): Curriculum? {
        val html = api.getCurriculumHtml(
            levelId = selection.levelId,
            yearId = selection.yearId,
            formId = selection.formId,
            specialtyId = selection.specialtyId,
            crsNo = selection.crsNo,
            crsSem = selection.crsSem
        )
        val curriculum = CurriculumParser.parseCurriculum(html) ?: return null
        val cached = CachedCurriculum(
            selection = selection,
            curriculum = curriculum,
            cachedAt = nowMillis()
        )
        dataStore.edit { it[CACHED_CURRICULUM] = json.encodeToString(cached) }
        return curriculum
    }

    val cachedCurriculumFlow: Flow<CachedCurriculum?> = dataStore.data.map { prefs ->
        val raw = prefs[CACHED_CURRICULUM] ?: return@map null
        runCatching { json.decodeFromString<CachedCurriculum>(raw) }.getOrNull()
    }

    suspend fun getCachedCurriculum(): CachedCurriculum? = cachedCurriculumFlow.first()

    suspend fun clearCache() {
        dataStore.edit { it.remove(CACHED_CURRICULUM) }
    }

    suspend fun refreshCachedCurriculum(): Curriculum? {
        val cached = getCachedCurriculum() ?: return null
        return loadCurriculum(cached.selection)
    }

    /**
     * Auto-detect curriculum params from the group name.
     * Returns true on success.
     */
    suspend fun tryAutoSetup(groupName: String): Boolean {
        val info = GroupNameParser.parse(groupName) ?: run {
            println("MadiAutoSetup[curriculum]: parse_name failed for '$groupName'")
            return false
        }
        println("MadiAutoSetup[curriculum]: parsed level=${info.level.id} form=${info.form} course=${info.course} specialty=${info.specialtyCode}")

        val selectorsHtml = api.getCurriculumSelectorsHtml(info.level.id)
        val selectors = CurriculumParser.parseSelectors(selectorsHtml)
        println("MadiAutoSetup[curriculum]: selectors years=${selectors.years.size} forms=${selectors.forms.size} specs=${selectors.specialties.size} courses=${selectors.courses.size}")

        if (selectors.years.isEmpty()) {
            println("MadiAutoSetup[curriculum]: no_years")
            return false
        }

        val formId = selectors.forms.firstOrNull { it == info.form }?.id
            ?: selectors.forms.firstOrNull()?.id
            ?: run {
                println("MadiAutoSetup[curriculum]: no_form (need=${info.form} have=${selectors.forms})")
                return false
            }

        val specialty = selectors.specialties.firstOrNull { spec ->
            val code = GroupNameParser.extractSpecialtyCode(spec.displayName)
            code == info.specialtyCode
        } ?: run {
            println("MadiAutoSetup[curriculum]: no_specialty (need=${info.specialtyCode} have=${selectors.specialties.map { GroupNameParser.extractSpecialtyCode(it.displayName) }})")
            return false
        }

        val currentMonth = Clock.System.now()
            .toLocalDateTime(TimeZone.currentSystemDefault()).monthNumber
        val isAutumn = currentMonth in 8..12 || currentMonth == 1
        val course = selectors.courses.firstOrNull {
            it.course == info.course && it.isAutumn == isAutumn
        } ?: selectors.courses.firstOrNull { it.course == info.course }
            ?: selectors.courses.firstOrNull()
            ?: run {
                println("MadiAutoSetup[curriculum]: no_course (need=${info.course} have=${selectors.courses.map { it.course to it.isAutumn }})")
                return false
            }

        // Same MADI quirk as calendar — newest year may be empty. Iterate.
        for (year in selectors.years) {
            val selection = CurriculumSelection(
                levelId = info.level.id,
                yearId = year.id,
                formId = formId,
                specialtyId = specialty.id,
                crsNo = course.id,
                crsSem = course.displayName
            )
            val cur = runCatching { loadCurriculum(selection) }.getOrNull()
            if (cur != null) {
                println("MadiAutoSetup[curriculum]: load_curriculum OK at yearId=${year.id} (${year.displayName})")
                return true
            }
            println("MadiAutoSetup[curriculum]: yearId=${year.id} (${year.displayName}) empty/404, trying next")
        }
        println("MadiAutoSetup[curriculum]: all_years_empty (${selectors.years.size} tried)")
        return false
    }

    private fun nowMillis(): Long = Clock.System.now().toEpochMilliseconds()
}
