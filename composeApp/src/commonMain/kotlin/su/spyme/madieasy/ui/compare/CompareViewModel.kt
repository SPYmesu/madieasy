package su.spyme.madieasy.ui.compare

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import su.spyme.madieasy.data.model.searchMatches
import su.spyme.madieasy.data.model.Group
import su.spyme.madieasy.data.model.GroupChoice
import su.spyme.madieasy.data.model.WeekSchedule
import su.spyme.madieasy.data.model.WeekType
import su.spyme.madieasy.data.repository.FavoriteGroupRepository
import su.spyme.madieasy.data.repository.ScheduleRepository

class CompareViewModel(
    private val repository: ScheduleRepository,
    private val favoriteRepository: FavoriteGroupRepository,
    val currentWeekType: WeekType,
) : ViewModel() {

    /** Имена избранных групп; `null`, пока не прочитаны. */
    val favorites: StateFlow<Set<String>?> =
        favoriteRepository.favoritesFlow.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    fun toggleFavorite(name: String) {
        viewModelScope.launch { favoriteRepository.toggle(name) }
    }

    // Пары числителя и знаменателя в одном слоте раньше не различались, и
    // показывалась первая попавшаяся. Начинаем с текущей недели.
    private val _weekType = MutableStateFlow(currentWeekType)
    val weekType: StateFlow<WeekType> = _weekType

    fun setWeekType(type: WeekType) { _weekType.value = type }

    private val _allGroups = MutableStateFlow<List<Group>>(emptyList())
    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery

    private val _filteredGroups = MutableStateFlow<List<GroupChoice>>(emptyList())
    val filteredGroups: StateFlow<List<GroupChoice>> = _filteredGroups

    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error

    // Обе стороны равноправны: слева по умолчанию своя группа, но у
    // преподавателя и заочки её нет — тогда человек выбирает обе руками,
    // а не смотрит на пустой экран.
    private val _leftGroup = MutableStateFlow<Group?>(null)
    val leftGroup: StateFlow<Group?> = _leftGroup

    private val _rightGroup = MutableStateFlow<Group?>(null)
    val rightGroup: StateFlow<Group?> = _rightGroup

    private val _leftSchedule = MutableStateFlow<WeekSchedule?>(null)
    val leftSchedule: StateFlow<WeekSchedule?> = _leftSchedule

    private val _rightSchedule = MutableStateFlow<WeekSchedule?>(null)
    val rightSchedule: StateFlow<WeekSchedule?> = _rightSchedule

    /** Сторона, для которой сейчас выбирают группу: 0, 1 или -1, когда обе заданы. */
    val pickingSide: StateFlow<Int> = combine(_leftGroup, _rightGroup) { left, right ->
        when {
            left == null -> 0
            right == null -> 1
            else -> -1
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, 0)

    init {
        viewModelScope.launch {
            val my = repository.getSelectedGroup()
            _leftGroup.value = my
            _allGroups.value = runCatching { repository.getGroups() }.getOrDefault(emptyList())
            if (my != null) {
                // Кэш может принадлежать другой группе (выбор сменили) – берём только свой.
                val cached = repository.getCachedSchedule()?.takeIf { it.isOf(my) }?.schedule
                // Кэша может не быть (или он пустой) — тогда без похода в сеть
                // экран навсегда останется пустым: показать нечего, а ошибки нет.
                val schedule = if (cached != null && cached.days.isNotEmpty()) cached
                else runCatching { repository.refreshSchedule(my) }.getOrNull()
                // Пока грузилось, слева могли выбрать другую группу или загрузить эту же заново.
                if (schedule != null && _leftGroup.value == my) _leftSchedule.value = schedule
            }
        }
        viewModelScope.launch {
            // Группу, уже занятую другой стороной, из списка убираем —
            // сравнивать её с собой незачем.
            combine(_allGroups, _searchQuery, _leftGroup, _rightGroup) { groups, rawQuery, left, right ->
                val taken = listOfNotNull(left?.name, right?.name)
                val q = rawQuery.trim()
                groups.filter {
                    it.name !in taken && searchMatches(it.name, q)
                }.map { GroupChoice(it.name, it.id) }
            }.collect { _filteredGroups.value = it }
        }
    }

    fun onSearchQueryChanged(query: String) { _searchQuery.value = query }

    fun selectGroup(side: Int, choice: GroupChoice) {
        val group = Group(choice.fullTimeId ?: return, choice.name)
        stopLoading(side)
        val (shown, result) = if (side == 0) _leftGroup to _leftSchedule else _rightGroup to _rightSchedule
        shown.value = group
        _searchQuery.value = ""
        _error.value = null
        _isLoading.value = true
        jobs[side] = viewModelScope.launch(start = CoroutineStart.LAZY) {
            try {
                result.value = repository.fetchSchedule(group.id, group.name)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                // Молчаливый catch оставлял экран пустым без объяснений.
                _error.value = e.message ?: ""
            }
            stopLoading(side)
        }.also { it.start() }
    }

    // Загрузка каждой стороны: новый выбор отменяет прежний.
    private val jobs = arrayOfNulls<Job>(2)

    private fun stopLoading(side: Int) {
        val job = jobs[side]
        jobs[side] = null
        _isLoading.value = jobs.any { it != null }
        job?.cancel()
    }

    fun clearSide(side: Int) {
        stopLoading(side)
        _error.value = null
        _searchQuery.value = ""
        if (side == 0) {
            _leftGroup.value = null
            _leftSchedule.value = null
        } else {
            _rightGroup.value = null
            _rightSchedule.value = null
        }
    }
}
