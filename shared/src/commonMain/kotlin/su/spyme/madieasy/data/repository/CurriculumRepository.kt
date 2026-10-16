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
import su.spyme.madieasy.data.model.*
import su.spyme.madieasy.data.network.MadiApi
import su.spyme.madieasy.data.network.ReserveApi
import su.spyme.madieasy.data.network.madiOrReserve
import su.spyme.madieasy.data.parser.CurriculumParser
import su.spyme.madieasy.data.parser.GroupNameParser

class CurriculumRepository(
    private val api: MadiApi,
    private val dataStore: DataStore<Preferences>,
    private val reserve: ReserveApi? = null,
) {
    companion object {
        private val CACHED_CURRICULUM = stringPreferencesKey("cached_curriculum")
    }

    suspend fun getEducationLevels(): List<EducationLevel> =
        reserve.madiOrReserve({ curriculumLevels() }) {
            // HTML здесь точно такой же, как у уровней календаря, —
            // используем тот же парсер, чтобы не плодить копии.
            su.spyme.madieasy.data.parser.CalendarParser.parseEducationLevels(api.getCurriculumLevelsHtml())
        }

    suspend fun getSelectors(levelId: Int): CurriculumSelectors =
        reserve.madiOrReserve({ curriculumSelectors(levelId) }) { CurriculumParser.parseSelectors(api.getCurriculumSelectorsHtml(levelId)) }

    suspend fun loadCurriculum(selection: CurriculumSelection): Curriculum? {
        val curriculum = reserve.madiOrReserve({ curriculum(selection) }) {
            CurriculumParser.parseCurriculum(
                api.getCurriculumHtml(
                    levelId = selection.levelId,
                    yearId = selection.yearId,
                    formId = selection.formId,
                    specialtyId = selection.specialtyId,
                    crsNo = selection.crsNo,
                    crsSem = selection.crsSem
                )
            )
        } ?: return null
        val cached = CachedCurriculum(
            selection = selection,
            curriculum = curriculum,
            cachedAt = nowMillis()
        )
        dataStore.edit { it[CACHED_CURRICULUM] = repoJson.encodeToString(cached) }
        return curriculum
    }

    val cachedCurriculumFlow: Flow<CachedCurriculum?> =
        dataStore.data.map { it.decode<CachedCurriculum>(CACHED_CURRICULUM) }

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
        val selectors = getSelectors(info.level.id)
        if (selectors.years.isEmpty()) return false

        val formId = info.pickFormId(selectors.forms) ?: return false
        val specialties = info.pickSpecialties(selectors.specialties).ifEmpty { return false }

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
        for (year in selectors.years.take(2)) for (specialty in specialties) {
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
