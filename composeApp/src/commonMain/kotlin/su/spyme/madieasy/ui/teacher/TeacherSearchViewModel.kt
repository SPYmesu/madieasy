package su.spyme.madieasy.ui.teacher

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import su.spyme.madieasy.data.model.Teacher
import su.spyme.madieasy.data.repository.FavoriteTeacherRepository
import su.spyme.madieasy.data.repository.TeacherRepository

class TeacherSearchViewModel(
    private val repository: TeacherRepository,
    private val favoriteRepository: FavoriteTeacherRepository,
    initialQuery: String = ""
) : ViewModel() {

    val favorites: StateFlow<List<Teacher>> = favoriteRepository.favoritesFlow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = emptyList()
    )

    private val _allTeachers = MutableStateFlow<List<Teacher>>(emptyList())
    private val _searchQuery = MutableStateFlow(initialQuery)
    private val _isLoading = MutableStateFlow(false)
    private val _error = MutableStateFlow<String?>(null)

    val searchQuery: StateFlow<String> = _searchQuery
    val isLoading: StateFlow<Boolean> = _isLoading
    val error: StateFlow<String?> = _error

    private val _filteredTeachers = MutableStateFlow<List<Teacher>>(emptyList())
    val filteredTeachers: StateFlow<List<Teacher>> = _filteredTeachers

    init {
        loadTeachers()
        viewModelScope.launch {
            combine(_allTeachers, _searchQuery) { teachers, query ->
                if (query.isBlank()) teachers
                else teachers.filter { it.name.contains(query, ignoreCase = true) }
            }.collect { _filteredTeachers.value = it }
        }
    }

    fun onSearchQueryChanged(query: String) {
        _searchQuery.value = query
    }

    fun loadTeachers() {
        viewModelScope.launch {
            _isLoading.value = true
            _error.value = null
            try {
                _allTeachers.value = repository.getTeachers()
            } catch (e: Exception) {
                _error.value = e.message ?: "Ошибка загрузки"
            } finally {
                _isLoading.value = false
            }
        }
    }
}
