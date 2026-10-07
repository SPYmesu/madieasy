package su.spyme.madieasy.ui.curriculum

import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import su.spyme.madieasy.data.model.CachedCurriculum
import su.spyme.madieasy.data.model.CourseSemesterOption
import su.spyme.madieasy.data.model.CurriculumSelection
import su.spyme.madieasy.data.repository.CurriculumRepository
import su.spyme.madieasy.ui.setup.StudySelectors
import su.spyme.madieasy.ui.setup.StudySetupViewModel

class CurriculumViewModel(
    private val repository: CurriculumRepository
) : StudySetupViewModel<CourseSemesterOption>(
    fetchLevels = { repository.getEducationLevels() },
    fetchSelectors = { levelId ->
        repository.getSelectors(levelId).run { StudySelectors(years, forms, specialties, courses) }
    },
    load = { state ->
        val course = state.selectedCourse!!
        repository.loadCurriculum(
            CurriculumSelection(
                levelId = state.selectedLevel!!.id,
                yearId = state.selectedYearId!!,
                formId = state.selectedFormId!!,
                specialtyId = state.selectedSpecialtyId!!,
                crsNo = course.id,
                crsSem = course.displayName
            )
        ) != null
    }
) {

    val cachedCurriculum: StateFlow<CachedCurriculum?> = repository.cachedCurriculumFlow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = null
    )

    fun refreshCachedCurriculum() {
        viewModelScope.launch {
            runCatching { repository.refreshCachedCurriculum() }
        }
    }
}
