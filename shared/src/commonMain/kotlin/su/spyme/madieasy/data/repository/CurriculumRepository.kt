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
        // HTML здесь точно такой же, как у уровней календаря, —
        // используем тот же парсер, чтобы не плодить копии.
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
     * Автоматически подбирает параметры учебного плана по имени группы
     * и загружает его. Возвращает true, если получилось.
     */
    suspend fun tryAutoSetup(groupName: String): Boolean {
        val info = GroupNameParser.parse(groupName) ?: return false
        val selectorsHtml = api.getCurriculumSelectorsHtml(info.level.id)
        val selectors = CurriculumParser.parseSelectors(selectorsHtml)
        if (selectors.years.isEmpty()) return false

        val formId = selectors.forms.firstOrNull { it == info.form }?.id
            ?: selectors.forms.firstOrNull()?.id
            ?: return false

        val specialty = selectors.specialties.firstOrNull { spec ->
            GroupNameParser.extractSpecialtyCode(spec.displayName) == info.specialtyCode
        } ?: return false

        val currentMonth = Clock.System.now()
            .toLocalDateTime(TimeZone.currentSystemDefault()).monthNumber
        val isAutumn = currentMonth in 8..12 || currentMonth == 1
        val course = selectors.courses.firstOrNull {
            it.course == info.course && it.isAutumn == isAutumn
        } ?: selectors.courses.firstOrNull { it.course == info.course }
            ?: selectors.courses.firstOrNull()
            ?: return false

        // Та же особенность МАДИ, что и у календаря: самый новый год
        // часто пустой, поэтому берём предыдущий. Глубже одного года не
        // отступаем — план позапрошлого года выглядит как настоящий, и
        // отличить его в интерфейсе нельзя. Годы у МАДИ идут по убыванию,
        // так что первые два — текущий и предыдущий.
        for (year in selectors.years.take(2)) {
            val selection = CurriculumSelection(
                levelId = info.level.id,
                yearId = year.id,
                formId = formId,
                specialtyId = specialty.id,
                crsNo = course.id,
                crsSem = course.displayName
            )
            if (runCatching { loadCurriculum(selection) }.getOrNull() != null) return true
        }
        return false
    }

    private fun nowMillis(): Long = Clock.System.now().toEpochMilliseconds()
}
