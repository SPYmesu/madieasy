package su.spyme.madieasy.ui.groups

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import su.spyme.madieasy.data.model.searchMatches
import su.spyme.madieasy.data.model.GroupChoice
import su.spyme.madieasy.data.model.ScheduleSubject
import su.spyme.madieasy.data.model.mergeGroupChoices
import su.spyme.madieasy.data.repository.FavoriteGroupRepository
import su.spyme.madieasy.data.repository.ScheduleRepository
import su.spyme.madieasy.data.repository.TeacherRepository
import su.spyme.madieasy.data.repository.loadAllTeachers
import su.spyme.madieasy.data.repository.ZaochRepository

enum class SubjectRole { STUDENT, TEACHER }

/**
 * Выбор субъекта расписания. Роль СТУДЕНТ — единый список групп (очные +
 * заочные), роль ПРЕПОДАВАТЕЛЬ — единый список преподавателей (очные из
 * API + заочные из скрапера, сматченные по ФИО с полным именем).
 */
class GroupSelectionViewModel(
    private val repository: ScheduleRepository,
    private val zaochRepository: ZaochRepository,
    private val teacherRepository: TeacherRepository,
    private val favoriteRepository: FavoriteGroupRepository,
) : ViewModel() {

    /** Имена избранных групп; `null`, пока не прочитаны. */
    val favorites: StateFlow<Set<String>?> =
        favoriteRepository.favoritesFlow.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    fun toggleFavorite(name: String) {
        viewModelScope.launch { favoriteRepository.toggle(name) }
    }

    private val _role = MutableStateFlow(SubjectRole.STUDENT)
    val role: StateFlow<SubjectRole> = _role

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery

    // Загрузка и ошибка у каждой роли свои: сбой преподавателей не прячет группы, и наоборот.
    private val groupsLoading = MutableStateFlow(false)
    private val teachersLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = combine(_role, groupsLoading, teachersLoading) { role, groups, teachers ->
        if (role == SubjectRole.TEACHER) teachers else groups
    }.stateIn(viewModelScope, SharingStarted.Eagerly, false)

    private val groupsError = MutableStateFlow<String?>(null)
    private val teachersError = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = combine(_role, groupsError, teachersError) { role, groups, teachers ->
        if (role == SubjectRole.TEACHER) teachers else groups
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private var allGroups = listOf<GroupChoice>()
    private var allTeachers = listOf<ScheduleSubject.Teacher>()
    private var teachersLoaded = false

    private val _filteredGroups = MutableStateFlow<List<GroupChoice>>(emptyList())
    val filteredGroups: StateFlow<List<GroupChoice>> = _filteredGroups

    private val _filteredTeachers = MutableStateFlow<List<ScheduleSubject.Teacher>>(emptyList())
    val filteredTeachers: StateFlow<List<ScheduleSubject.Teacher>> = _filteredTeachers

    init {
        loadGroups()
    }

    fun setRole(role: SubjectRole) {
        if (role == _role.value) return
        _role.value = role
        _searchQuery.value = ""
        applyFilter()
        // Флаг, а не пустота списка: если преподавателей у МАДИ вернулось
        // ноль, по пустому списку мы бы ходили в сеть на каждое
        // переключение тумблера.
        if (role == SubjectRole.TEACHER && !teachersLoaded && !teachersLoading.value) loadTeachers()
    }

    fun onSearchQueryChanged(query: String) {
        _searchQuery.value = query
        applyFilter()
    }

    private fun applyFilter() {
        val q = _searchQuery.value.trim()
        _filteredGroups.value = if (q.isBlank()) allGroups
            else allGroups.filter { searchMatches(it.name, q) }
        _filteredTeachers.value = if (q.isBlank()) allTeachers
            else allTeachers.filter { searchMatches(it.displayName, q) }
    }

    fun selectGroup(choice: GroupChoice) {
        viewModelScope.launch {
            repository.saveSelectedSubject(
                if (choice.isExtramural) ScheduleSubject.ExtramuralGroup(choice.name)
                else ScheduleSubject.FullTimeGroup(choice.fullTimeId!!, choice.name)
            )
        }
    }

    fun selectTeacher(teacher: ScheduleSubject.Teacher) {
        viewModelScope.launch { repository.saveSelectedSubject(teacher) }
    }

    fun loadGroups() {
        viewModelScope.launch {
            groupsLoading.value = true
            groupsError.value = null
            try {
                val fullTime = repository.getGroups()
                val extramural = runCatching { zaochRepository.getGroupKeys() }.getOrDefault(emptyList())
                allGroups = mergeGroupChoices(fullTime, extramural)
                applyFilter()
            } catch (e: Exception) {
                groupsError.value = e.message
            } finally {
                groupsLoading.value = false
            }
        }
    }

    private fun loadTeachers() {
        viewModelScope.launch {
            teachersLoading.value = true
            teachersError.value = null
            try {
                allTeachers = loadAllTeachers(teacherRepository, zaochRepository)
                teachersLoaded = true
                applyFilter()
            } catch (e: Exception) {
                teachersError.value = e.message
            } finally {
                teachersLoading.value = false
            }
        }
    }

    fun retry() {
        if (_role.value == SubjectRole.STUDENT) loadGroups() else loadTeachers()
    }
}
