package su.spyme.madieasy.ui.teacher

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import su.spyme.madieasy.data.model.ExamScheduleState
import su.spyme.madieasy.data.model.Teacher
import su.spyme.madieasy.data.model.TeacherSchedule
import su.spyme.madieasy.data.repository.FavoriteTeacherRepository
import su.spyme.madieasy.data.repository.TeacherRepository

class TeacherScheduleViewModel(
    private val repository: TeacherRepository,
    private val favoriteRepository: FavoriteTeacherRepository,
    val prId: Int,
    val prName: String
) : ViewModel() {

    private val _schedule = MutableStateFlow<TeacherSchedule?>(null)
    val schedule: StateFlow<TeacherSchedule?> = _schedule

    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error

    private val _examState = MutableStateFlow<ExamScheduleState?>(null)
    val examState: StateFlow<ExamScheduleState?> = _examState

    private val _showExams = MutableStateFlow(false)
    val showExams: StateFlow<Boolean> = _showExams

    fun toggleExams() {
        _showExams.value = !_showExams.value
        if (_showExams.value && _examState.value == null) loadExams()
    }

    private fun loadExams() {
        viewModelScope.launch {
            try {
                _examState.value = repository.getExamSchedule(prId, prName)
            } catch (_: Exception) { }
        }
    }

    val isFavorite: StateFlow<Boolean> = favoriteRepository.favoritesFlow
        .map { list -> list.any { it.id == prId } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    fun toggleFavorite() {
        viewModelScope.launch {
            if (isFavorite.value) {
                favoriteRepository.removeFavorite(prId)
            } else {
                favoriteRepository.addFavorite(Teacher(prId, prName))
            }
        }
    }

    init {
        load()
    }

    fun load() {
        viewModelScope.launch {
            _isLoading.value = true
            _error.value = null
            try {
                _schedule.value = repository.getSchedule(prId, prName)
                if (_schedule.value == null) {
                    _error.value = "Расписание не найдено"
                }
            } catch (e: Exception) {
                _error.value = e.message ?: "Ошибка"
            } finally {
                _isLoading.value = false
            }
        }
    }
}
