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
import su.spyme.madieasy.data.model.Retake
import su.spyme.madieasy.data.model.ScheduleSubject
import su.spyme.madieasy.data.model.TeacherSchedule
import su.spyme.madieasy.data.model.WeekType
import su.spyme.madieasy.data.model.ZaochLesson
import su.spyme.madieasy.data.repository.FavoriteTeacherRepository
import su.spyme.madieasy.data.repository.TeacherRepository
import su.spyme.madieasy.data.repository.ZaochRepository
import su.spyme.madieasy.di.AppDependencies

/**
 * Расписание преподавателя для просмотра (из поиска / из пары). Показывает
 * и очную недельную сетку, и заочные пары по датам. `fullTimeId == -1`
 * означает «нет очного источника», `extramuralKey.isEmpty()` — «нет заочного».
 */
class TeacherScheduleViewModel(
    private val repository: TeacherRepository,
    private val zaochRepository: ZaochRepository,
    private val favoriteRepository: FavoriteTeacherRepository,
    val displayName: String,
    val fullTimeId: Int,
    val fullTimeName: String,
    val extramuralKey: String,
    val currentWeekType: WeekType,
) : ViewModel() {

    // Без недели в одном списке стояли пары и числителя, и знаменателя, и
    // нельзя было понять, где преподаватель будет завтра.
    private val _weekType = MutableStateFlow(currentWeekType)
    val weekType: StateFlow<WeekType> = _weekType

    fun setWeekType(type: WeekType) { _weekType.value = type }

    private val _schedule = MutableStateFlow<TeacherSchedule?>(null)
    val schedule: StateFlow<TeacherSchedule?> = _schedule

    private val _zaochLessons = MutableStateFlow<List<ZaochLesson>>(emptyList())
    val zaochLessons: StateFlow<List<ZaochLesson>> = _zaochLessons

    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error

    /** Только заочный преподаватель, и на этот учебный год МАДИ ещё ничего не выложил. */
    private val _notPublished = MutableStateFlow(false)
    val notPublished: StateFlow<Boolean> = _notPublished

    private val _examState = MutableStateFlow<ExamScheduleState?>(null)
    val examState: StateFlow<ExamScheduleState?> = _examState

    private val _showExams = MutableStateFlow(false)
    val showExams: StateFlow<Boolean> = _showExams

    /** Есть ли очный источник: от него зависит недельная сетка и экзамены. */
    val hasFullTime get() = fullTimeId != -1 && fullTimeName.isNotEmpty()

    fun toggleExams() {
        _showExams.value = !_showExams.value
        if (!_showExams.value || !hasFullTime) return
        // Не ответили в прошлый раз – спрашиваем снова, хотя сами экзамены уже есть.
        if (_examState.value == null || _retakes.value == null) loadRetakes()
        if (_examState.value == null) loadExams()
    }

    /** Будущие пересдачи преподавателя из графиков МАДИ — с нашего сервера. */
    private val _retakes = MutableStateFlow<List<Retake>?>(emptyList())
    val retakes: StateFlow<List<Retake>?> = _retakes

    // Последний удачный ответ: сбой обновления не прячет показанное.
    private var loadedRetakes: List<Retake>? = null

    private fun loadRetakes() {
        viewModelScope.launch {
            AppDependencies.retakes(teacher = fullTimeName)?.let { loadedRetakes = it }
            _retakes.value = loadedRetakes
        }
    }

    private fun loadExams() {
        viewModelScope.launch {
            try {
                _examState.value = repository.getExamSchedule(fullTimeId, fullTimeName)
            } catch (_: Exception) { }
        }
    }

    /** Субъект целиком — его же кладём в избранное, чтобы не терять заочный ключ. */
    private val subject: ScheduleSubject.Teacher = ScheduleSubject.Teacher(
        displayName = displayName,
        fullTimeId = fullTimeId.takeIf { hasFullTime },
        fullTimeName = fullTimeName.takeIf { hasFullTime },
        extramuralKey = extramuralKey.takeIf { it.isNotEmpty() },
    )

    val isFavorite: StateFlow<Boolean> = favoriteRepository.favoritesFlow
        .map { list ->
            canFavorite && list.any {
                FavoriteTeacherRepository.favKey(it) == FavoriteTeacherRepository.favKey(subject)
            }
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    /** Заочный преподаватель тоже попадает в избранное — у него есть свой ключ. */
    val canFavorite: Boolean get() = hasFullTime || extramuralKey.isNotEmpty()

    fun toggleFavorite() {
        if (!canFavorite) return
        viewModelScope.launch {
            if (isFavorite.value) favoriteRepository.removeFavorite(subject)
            else favoriteRepository.addFavorite(subject)
        }
    }

    init {
        load()
    }

    fun load() {
        viewModelScope.launch {
            _isLoading.value = true
            _error.value = null
            // Источники независимы: падение очного расписания не должно
            // прятать заочные пары того же преподавателя, и наоборот.
            var failure: String? = null
            if (hasFullTime) {
                try {
                    _schedule.value = repository.getSchedule(fullTimeId, fullTimeName)
                } catch (e: Exception) {
                    failure = e.message
                }
            }
            if (extramuralKey.isNotEmpty()) {
                try {
                    _zaochLessons.value =
                        zaochRepository.getLessons(ZaochRepository.ZAOCH_TEACHER_SECTIONS, extramuralKey)
                } catch (e: Exception) {
                    failure = e.message
                }
            }
            _notPublished.value = failure == null && !hasFullTime && _zaochLessons.value.isEmpty()
            if (_schedule.value == null && _zaochLessons.value.isEmpty() && !_notPublished.value) {
                // Пустая строка — сигнал экрану показать локализованный
                // текст через resolveErrorText(); русский литерал здесь
                // уезжал в UI как есть на всех четырёх языках.
                _error.value = failure ?: ""
            }
            _isLoading.value = false
        }
    }
}
