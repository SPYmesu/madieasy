package su.spyme.madieasy.ui.groups

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import su.spyme.madieasy.data.model.Group
import su.spyme.madieasy.data.repository.ScheduleRepository

class GroupSelectionViewModel(
    private val repository: ScheduleRepository
) : ViewModel() {

    private val _allGroups = MutableStateFlow<List<Group>>(emptyList())
    private val _searchQuery = MutableStateFlow("")
    private val _isLoading = MutableStateFlow(false)
    private val _error = MutableStateFlow<String?>(null)

    val searchQuery: StateFlow<String> = _searchQuery
    val isLoading: StateFlow<Boolean> = _isLoading
    val error: StateFlow<String?> = _error

    private val _filteredGroups = MutableStateFlow<List<Group>>(emptyList())
    val filteredGroups: StateFlow<List<Group>> = _filteredGroups

    init {
        loadGroups()
        viewModelScope.launch {
            combine(_allGroups, _searchQuery) { groups, query ->
                if (query.isBlank()) groups
                else groups.filter { it.name.contains(query, ignoreCase = true) }
            }.collect { _filteredGroups.value = it }
        }
    }

    fun onSearchQueryChanged(query: String) {
        _searchQuery.value = query
    }

    fun selectGroup(group: Group) {
        viewModelScope.launch {
            repository.saveSelectedGroup(group)
        }
    }

    fun loadGroups() {
        viewModelScope.launch {
            _isLoading.value = true
            _error.value = null
            try {
                _allGroups.value = repository.getGroups()
            } catch (e: Exception) {
                _error.value = e.message ?: "Ошибка загрузки групп"
            } finally {
                _isLoading.value = false
            }
        }
    }

    fun refreshGroups() {
        viewModelScope.launch {
            _isLoading.value = true
            _error.value = null
            try {
                _allGroups.value = repository.refreshGroups()
            } catch (e: Exception) {
                _error.value = e.message ?: "Ошибка загрузки групп"
            } finally {
                _isLoading.value = false
            }
        }
    }
}
