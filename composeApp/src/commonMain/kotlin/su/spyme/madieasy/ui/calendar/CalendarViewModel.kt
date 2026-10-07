package su.spyme.madieasy.ui.calendar

import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import su.spyme.madieasy.data.model.CachedCalendar
import su.spyme.madieasy.data.model.CalendarSelection
import su.spyme.madieasy.data.repository.CalendarRepository
import su.spyme.madieasy.ui.setup.StudySelectors
import su.spyme.madieasy.ui.setup.StudySetupViewModel

class CalendarViewModel(
    private val repository: CalendarRepository
) : StudySetupViewModel<Int>(
    fetchLevels = { repository.getEducationLevels() },
    fetchSelectors = { levelId ->
        repository.getSelectors(levelId).run { StudySelectors(years, forms, specialties, courses) }
    },
    load = { state ->
        repository.loadCalendar(
            CalendarSelection(
                levelId = state.selectedLevel!!.id,
                yearId = state.selectedYearId!!,
                formId = state.selectedFormId!!,
                specialtyId = state.selectedSpecialtyId!!,
                courseNo = state.selectedCourse!!
            )
        ) != null
    }
) {

    val cachedCalendar: StateFlow<CachedCalendar?> = repository.cachedCalendarFlow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = null
    )

    fun refreshCachedCalendar() {
        viewModelScope.launch {
            runCatching { repository.refreshCachedCalendar() }
        }
    }
}
