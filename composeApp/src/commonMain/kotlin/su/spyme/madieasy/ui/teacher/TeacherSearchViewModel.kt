package su.spyme.madieasy.ui.teacher

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import su.spyme.madieasy.data.model.searchMatches
import su.spyme.madieasy.data.model.ScheduleSubject
import su.spyme.madieasy.data.model.Teacher
import su.spyme.madieasy.data.model.mergeTeachers
import su.spyme.madieasy.data.repository.FavoriteTeacherRepository
import su.spyme.madieasy.data.repository.TeacherRepository
import su.spyme.madieasy.data.repository.ZaochRepository

class TeacherSearchViewModel(
    private val repository: TeacherRepository,
    private val zaochRepository: ZaochRepository,
    private val favoriteRepository: FavoriteTeacherRepository,
    initialQuery: String = ""
) : ViewModel() {

    val favorites: StateFlow<List<ScheduleSubject.Teacher>> = favoriteRepository.favoritesFlow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = emptyList()
    )

    private val _allTeachers = MutableStateFlow<List<ScheduleSubject.Teacher>>(emptyList())
    private val _searchQuery = MutableStateFlow(initialQuery)
    private val _isLoading = MutableStateFlow(false)
    private val _error = MutableStateFlow<String?>(null)

    val searchQuery: StateFlow<String> = _searchQuery
    val isLoading: StateFlow<Boolean> = _isLoading
    val error: StateFlow<String?> = _error

    // Единый список: очные (API) + заочные (скрапер), сматченные по ФИО,
    // с полным именем, как в выборе субъекта.
    private val _filteredTeachers = MutableStateFlow<List<ScheduleSubject.Teacher>>(emptyList())
    val filteredTeachers: StateFlow<List<ScheduleSubject.Teacher>> = _filteredTeachers

    init {
        loadTeachers()
        viewModelScope.launch {
            combine(_allTeachers, _searchQuery) { teachers, rawQuery ->
                val query = rawQuery.trim()
                if (query.isBlank()) teachers
                else teachers.filter { searchMatches(it.displayName, query) }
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
                val fullTime = repository.getTeachers()
                val extramural = runCatching { zaochRepository.getTeacherKeys() }.getOrDefault(emptyList())
                _allTeachers.value = mergeTeachers(fullTime, extramural)
            } catch (e: Exception) {
                _error.value = e.message
            } finally {
                _isLoading.value = false
            }
        }
    }
}
