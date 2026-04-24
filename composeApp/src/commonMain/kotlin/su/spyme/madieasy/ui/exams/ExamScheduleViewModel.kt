package su.spyme.madieasy.ui.exams

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import su.spyme.madieasy.data.model.ExamScheduleState
import su.spyme.madieasy.data.model.Group
import su.spyme.madieasy.data.repository.ScheduleRepository

class ExamScheduleViewModel(
    private val repository: ScheduleRepository
) : ViewModel() {

    val selectedGroup: StateFlow<Group?> = repository.selectedGroupFlow().stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = null
    )

    private val _state = MutableStateFlow<ExamScheduleState?>(null)
    val state: StateFlow<ExamScheduleState?> = _state

    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading

    init {
        viewModelScope.launch {
            val cached = repository.getCachedExamSchedule()
            if (cached != null) {
                _state.value = cached.state
            } else {
                refresh()
            }
        }
    }

    fun refresh() {
        viewModelScope.launch {
            val group = repository.getSelectedGroup() ?: return@launch
            _isLoading.value = true
            try {
                _state.value = repository.refreshExamSchedule(group.id)
            } catch (_: Exception) {
            } finally {
                _isLoading.value = false
            }
        }
    }
}
