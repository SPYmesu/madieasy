package su.spyme.madieasy.ui.exams

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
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

    // Слушаем кэш напрямую — тогда обновления, инициированные где-то
    // ещё (например, кнопкой «Обновить всё» на ScheduleScreen), сразу
    // подтянутся, и пользователю не придётся перезаходить на экран.
    val state: StateFlow<ExamScheduleState?> =
        repository.cachedExamScheduleFlow()
            .map { it?.state }
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.Eagerly,
                initialValue = null
            )

    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading

    /** МАДИ не ответил на последнее обновление. */
    private val _loadFailed = MutableStateFlow(false)
    val loadFailed: StateFlow<Boolean> = _loadFailed

    init {
        viewModelScope.launch {
            if (repository.getCachedExamSchedule() == null) refresh()
        }
    }

    fun refresh() {
        viewModelScope.launch {
            val group = repository.getSelectedGroup() ?: return@launch
            _isLoading.value = true
            try {
                repository.refreshExamSchedule(group.id)
                _loadFailed.value = false
            } catch (_: Exception) {
                _loadFailed.value = true
            } finally {
                _isLoading.value = false
            }
        }
    }
}
