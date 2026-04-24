package su.spyme.madieasy.ui.calendar

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import su.spyme.madieasy.data.model.*
import su.spyme.madieasy.data.repository.CalendarRepository

data class CalendarSetupState(
    val levels: List<EducationLevel> = emptyList(),
    val selectedLevel: EducationLevel? = null,
    val selectors: CalendarSelectors? = null,
    val selectedYearId: Int? = null,
    val selectedFormId: Int? = null,
    val selectedSpecialtyId: Int? = null,
    val selectedCourseNo: Int? = null,
    val isLoading: Boolean = false,
    val error: String? = null,
    val finished: Boolean = false
) {
    val canApply: Boolean
        get() = selectedLevel != null && selectedYearId != null && selectedFormId != null &&
            selectedSpecialtyId != null && selectedCourseNo != null
}

class CalendarViewModel(
    private val repository: CalendarRepository
) : ViewModel() {

    private val _setupState = MutableStateFlow(CalendarSetupState())
    val setupState: StateFlow<CalendarSetupState> = _setupState.asStateFlow()

    val cachedCalendar: StateFlow<CachedCalendar?> = repository.cachedCalendarFlow.stateIn(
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
                    error = e.message ?: "Ошибка загрузки"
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
            selectedCourseNo = null
        )
        viewModelScope.launch {
            _setupState.value = _setupState.value.copy(isLoading = true, error = null)
            try {
                val selectors = repository.getSelectors(level.id)
                _setupState.value = _setupState.value.copy(
                    selectors = selectors,
                    selectedYearId = selectors.years.firstOrNull()?.id,
                    selectedFormId = selectors.forms.firstOrNull()?.id,
                    selectedCourseNo = selectors.courses.firstOrNull(),
                    isLoading = false
                )
            } catch (e: Exception) {
                _setupState.value = _setupState.value.copy(
                    isLoading = false,
                    error = e.message ?: "Ошибка загрузки"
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

    fun selectCourse(no: Int) {
        _setupState.value = _setupState.value.copy(selectedCourseNo = no)
    }

    fun apply() {
        val state = _setupState.value
        if (!state.canApply) return
        val selection = CalendarSelection(
            levelId = state.selectedLevel!!.id,
            yearId = state.selectedYearId!!,
            formId = state.selectedFormId!!,
            specialtyId = state.selectedSpecialtyId!!,
            courseNo = state.selectedCourseNo!!
        )
        viewModelScope.launch {
            _setupState.value = state.copy(isLoading = true, error = null)
            try {
                val cal = repository.loadCalendar(selection)
                if (cal == null) {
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

    fun refreshCachedCalendar() {
        viewModelScope.launch {
            runCatching { repository.refreshCachedCalendar() }
        }
    }
}
