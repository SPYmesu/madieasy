package su.spyme.madieasy.ui.exams

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.datetime.todayIn
import su.spyme.madieasy.data.model.examSession
import su.spyme.madieasy.data.model.ExamScheduleState
import su.spyme.madieasy.data.model.Group
import su.spyme.madieasy.data.model.Retake
import su.spyme.madieasy.data.repository.ScheduleRepository
import su.spyme.madieasy.di.AppDependencies

class ExamScheduleViewModel(
    private val repository: ScheduleRepository,
    calendarRepository: su.spyme.madieasy.data.repository.CalendarRepository,
) : ViewModel() {

    /** Сроки сессии по графику учебного процесса — пока МАДИ не выложил экзамены, их видно хотя бы так. */
    val session: StateFlow<su.spyme.madieasy.data.model.DateRange?> = calendarRepository.cachedCalendarFlow
        .map { cached: su.spyme.madieasy.data.model.CachedCalendar? ->
            val today = su.spyme.madieasy.data.model.madiToday()
            cached?.calendar?.examSession(today)
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val selectedGroup: StateFlow<Group?> = repository.selectedGroupFlow().stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = null
    )

    // Слушаем кэш напрямую — тогда обновления, инициированные где-то
    // ещё (например, кнопкой «Обновить всё» на ScheduleScreen), сразу
    // подтянутся, и пользователю не придётся перезаходить на экран.
    // Кэш один на всех: после смены группы без сети в нём сессия прежней —
    // её не показываем, ждём загрузки для выбранной.
    val state: StateFlow<ExamScheduleState?> =
        combine(repository.cachedExamScheduleFlow(), selectedGroup) { cached, group ->
            cached?.takeIf { it.isOf(group) }?.state
        }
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

    /** Будущие пересдачи группы из графиков МАДИ — с нашего сервера, без кэша. */
    private val _retakes = MutableStateFlow<List<Retake>?>(emptyList())
    val retakes: StateFlow<List<Retake>?> = _retakes

    init {
        viewModelScope.launch {
            val group = repository.getSelectedGroup()
            val cached = repository.getCachedExamSchedule()
            // Id сменился – кэш свой, но прежний: показываем и обновляем.
            if (cached == null || !cached.isOf(group) || cached.groupId != group?.id) refresh() else loadRetakes()
        }
    }

    // Последний удачный ответ и его группа: сбой обновления не прячет показанное.
    private var loadedRetakes: Pair<String, List<Retake>>? = null

    private fun loadRetakes() {
        viewModelScope.launch {
            val group = repository.getSelectedGroup() ?: return@launch
            AppDependencies.retakes(group = group.name)?.let { loadedRetakes = group.name to it }
            _retakes.value = loadedRetakes?.takeIf { it.first == group.name }?.second
        }
    }

    fun refresh() {
        loadRetakes()
        viewModelScope.launch {
            val group = repository.getSelectedGroup() ?: return@launch
            _isLoading.value = true
            try {
                repository.refreshExamSchedule(group)
                _loadFailed.value = false
            } catch (_: Exception) {
                _loadFailed.value = true
            } finally {
                _isLoading.value = false
            }
        }
    }
}
