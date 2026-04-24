package su.spyme.madieasy.ui.curriculum

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import su.spyme.madieasy.data.model.*
import su.spyme.madieasy.data.repository.CurriculumRepository

data class CurriculumSetupState(
    val levels: List<EducationLevel> = emptyList(),
    val selectedLevel: EducationLevel? = null,
    val selectors: CurriculumSelectors? = null,
    val selectedYearId: Int? = null,
    val selectedFormId: Int? = null,
    val selectedSpecialtyId: Int? = null,
    val selectedCrsNo: Int? = null,
    val selectedCrsSem: String? = null,
    val isLoading: Boolean = false,
    val error: String? = null,
    val finished: Boolean = false
) {
    val canApply: Boolean
        get() = selectedLevel != null && selectedYearId != null && selectedFormId != null &&
            selectedSpecialtyId != null && selectedCrsNo != null && selectedCrsSem != null
}

class CurriculumViewModel(
    private val repository: CurriculumRepository
) : ViewModel() {

    private val _setupState = MutableStateFlow(CurriculumSetupState())
    val setupState: StateFlow<CurriculumSetupState> = _setupState.asStateFlow()

    val cachedCurriculum: StateFlow<CachedCurriculum?> = repository.cachedCurriculumFlow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = null
    )

    init {
        loadLevels()
    }

    fun loadLevels() {
        viewModelScope.launch {
            _setupState.value = _setupState.value.copy(isLoading = true, error = null)
            try {
                val levels = repository.getEducationLevels()
                _setupState.value = _setupState.value.copy(levels = levels, isLoading = false)
            } catch (e: Exception) {
                _setupState.value = _setupState.value.copy(
                    isLoading = false,
                    error = e.message ?: "Ошибка"
                )
            }
        }
    }

    fun selectLevel(level: EducationLevel) {
        _setupState.value = _setupState.value.copy(
            selectedLevel = level,
            selectors = null,
            selectedYearId = null,
            selectedFormId = null,
            selectedSpecialtyId = null,
            selectedCrsNo = null,
            selectedCrsSem = null
        )
        viewModelScope.launch {
            _setupState.value = _setupState.value.copy(isLoading = true, error = null)
            try {
                val selectors = repository.getSelectors(level.id)
                _setupState.value = _setupState.value.copy(
                    selectors = selectors,
                    selectedYearId = selectors.years.firstOrNull()?.id,
                    selectedFormId = selectors.forms.firstOrNull()?.id,
                    selectedCrsNo = selectors.courses.firstOrNull()?.id,
                    selectedCrsSem = selectors.courses.firstOrNull()?.displayName,
                    isLoading = false
                )
            } catch (e: Exception) {
                _setupState.value = _setupState.value.copy(
                    isLoading = false,
                    error = e.message ?: "Ошибка"
                )
            }
        }
    }

    fun selectYear(id: Int) {
        _setupState.value = _setupState.value.copy(selectedYearId = id)
    }

    fun selectForm(id: Int) {
        _setupState.value = _setupState.value.copy(selectedFormId = id)
    }

    fun selectSpecialty(id: Int) {
        _setupState.value = _setupState.value.copy(selectedSpecialtyId = id)
    }

    fun selectCourse(option: CourseSemesterOption) {
        _setupState.value = _setupState.value.copy(
            selectedCrsNo = option.id,
            selectedCrsSem = option.displayName
        )
    }

    fun apply() {
        val state = _setupState.value
        if (!state.canApply) return
        val selection = CurriculumSelection(
            levelId = state.selectedLevel!!.id,
            yearId = state.selectedYearId!!,
            formId = state.selectedFormId!!,
            specialtyId = state.selectedSpecialtyId!!,
            crsNo = state.selectedCrsNo!!,
            crsSem = state.selectedCrsSem!!
        )
        viewModelScope.launch {
            _setupState.value = state.copy(isLoading = true, error = null)
            try {
                val curr = repository.loadCurriculum(selection)
                if (curr == null) {
                    _setupState.value = _setupState.value.copy(
                        isLoading = false,
                        error = "no_data"
                    )
                } else {
                    _setupState.value = _setupState.value.copy(
                        isLoading = false,
                        finished = true
                    )
                }
            } catch (e: Exception) {
                _setupState.value = _setupState.value.copy(
                    isLoading = false,
                    error = e.message ?: "Ошибка"
                )
            }
        }
    }

    fun resetFinished() {
        _setupState.value = _setupState.value.copy(finished = false)
    }

    fun refreshCachedCurriculum() {
        viewModelScope.launch {
            runCatching { repository.refreshCachedCurriculum() }
        }
    }
}
