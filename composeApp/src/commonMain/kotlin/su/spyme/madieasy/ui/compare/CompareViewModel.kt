package su.spyme.madieasy.ui.compare

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import su.spyme.madieasy.data.model.Group
import su.spyme.madieasy.data.model.WeekSchedule
import su.spyme.madieasy.data.parser.ScheduleParser
import su.spyme.madieasy.data.repository.ScheduleRepository

class CompareViewModel(
    private val repository: ScheduleRepository
) : ViewModel() {

    private val _allGroups = MutableStateFlow<List<Group>>(emptyList())
    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery

    private val _filteredGroups = MutableStateFlow<List<Group>>(emptyList())
    val filteredGroups: StateFlow<List<Group>> = _filteredGroups

    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading

    private val _selectedGroup = MutableStateFlow<Group?>(null)
    val selectedGroup: StateFlow<Group?> = _selectedGroup

    private val _mySchedule = MutableStateFlow<WeekSchedule?>(null)
    val mySchedule: StateFlow<WeekSchedule?> = _mySchedule

    private val _otherSchedule = MutableStateFlow<WeekSchedule?>(null)
    val otherSchedule: StateFlow<WeekSchedule?> = _otherSchedule

    private val _myGroup = MutableStateFlow<Group?>(null)
    val myGroup: StateFlow<Group?> = _myGroup

    init {
        viewModelScope.launch {
            val my = repository.getSelectedGroup()
            _myGroup.value = my
            // Свою группу из списка убираем — сравнивать её с собой незачем.
            _allGroups.value = repository.getGroups().filter { it.id != my?.id }
            val cached = repository.getCachedSchedule()?.schedule
            // Кэша может не быть (или он пустой) — тогда без похода в сеть
            // экран навсегда останется пустым: показать нечего, а ошибки нет.
            _mySchedule.value = if (cached != null && cached.days.isNotEmpty()) cached
            else my?.let { runCatching { repository.refreshSchedule(it.id) }.getOrNull() }
        }
        viewModelScope.launch {
            combine(_allGroups, _searchQuery) { groups, rawQuery ->
                val q = rawQuery.trim()
                if (q.isBlank()) groups else groups.filter { it.name.contains(q, ignoreCase = true) }
            }.collect { _filteredGroups.value = it }
        }
    }

    fun onSearchQueryChanged(query: String) { _searchQuery.value = query }

    fun selectGroup(group: Group) {
        _selectedGroup.value = group
        _searchQuery.value = ""
        viewModelScope.launch {
            _isLoading.value = true
            try {
                val html = su.spyme.madieasy.di.AppDependencies.madiApi.getScheduleHtml(group.id)
                _otherSchedule.value = ScheduleParser.parseSchedule(html)
            } catch (_: Exception) { }
            _isLoading.value = false
        }
    }

    fun clearSelection() {
        _selectedGroup.value = null
        _otherSchedule.value = null
    }
}
