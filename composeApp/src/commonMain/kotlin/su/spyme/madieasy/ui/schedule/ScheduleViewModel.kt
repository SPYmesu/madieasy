package su.spyme.madieasy.ui.schedule

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.datetime.Clock
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.daysUntil
import kotlinx.datetime.isoDayNumber
import kotlinx.datetime.minus
import kotlinx.datetime.toLocalDateTime
import su.spyme.madieasy.data.model.*
import su.spyme.madieasy.data.notification.NotificationPlanner
import su.spyme.madieasy.refreshWidget
import su.spyme.madieasy.data.repository.CalendarRepository
import su.spyme.madieasy.data.repository.CurriculumRepository
import su.spyme.madieasy.data.repository.NoteRepository
import su.spyme.madieasy.data.repository.PinRepository
import su.spyme.madieasy.data.repository.ScheduleRepository
import su.spyme.madieasy.data.repository.SettingsRepository

class ScheduleViewModel(
    private val repository: ScheduleRepository,
    private val calendarRepository: CalendarRepository,
    private val settingsRepository: SettingsRepository,
    private val curriculumRepository: CurriculumRepository,
    private val pinRepository: PinRepository,
    private val noteRepository: NoteRepository
) : ViewModel() {

    private val _schedule = MutableStateFlow<WeekSchedule?>(null)
    val schedule: StateFlow<WeekSchedule?> = _schedule

    private val _weekType = MutableStateFlow(WeekType.UNKNOWN)
    val weekType: StateFlow<WeekType> = _weekType

    private val _selectedGroup = MutableStateFlow<Group?>(null)
    val selectedGroup: StateFlow<Group?> = _selectedGroup

    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error

    private val _isReady = MutableStateFlow(false)
    val isReady: StateFlow<Boolean> = _isReady

    private val _cachedAt = MutableStateFlow<Long?>(null)
    val cachedAt: StateFlow<Long?> = _cachedAt

    private val _weekCalendar = MutableStateFlow<List<WeekCalendarEntry>>(emptyList())
    val weekCalendar: StateFlow<List<WeekCalendarEntry>> = _weekCalendar

    private val _examState = MutableStateFlow<ExamScheduleState?>(null)
    val examState: StateFlow<ExamScheduleState?> = _examState

    val lessonNotes: StateFlow<List<LessonNote>> = noteRepository.notesFlow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = emptyList()
    )

    fun saveNote(subject: String, dayOfWeek: Int, text: String) {
        viewModelScope.launch { noteRepository.saveNote(subject, dayOfWeek, text) }
    }

    fun deleteNote(subject: String, dayOfWeek: Int) {
        viewModelScope.launch { noteRepository.deleteNote(subject, dayOfWeek) }
    }

    val lessonPins: StateFlow<List<LessonPin>> = pinRepository.pinsFlow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = emptyList()
    )

    fun pinLesson(pin: LessonPin) {
        viewModelScope.launch { pinRepository.pinLesson(pin) }
    }

    fun unpinLesson(weekStartEpochDays: Int, dayOfWeekIso: Int, timeSlot: String) {
        viewModelScope.launch { pinRepository.unpinLesson(weekStartEpochDays, dayOfWeekIso, timeSlot) }
    }

    val academicCalendar: StateFlow<AcademicCalendar?> =
        calendarRepository.cachedCalendarFlow
            .let { flow ->
                kotlinx.coroutines.flow.flow {
                    flow.collect { emit(it?.calendar) }
                }
            }
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.Eagerly,
                initialValue = null
            )

    private val _allGroups = MutableStateFlow<List<Group>>(emptyList())

    val yearTransitionPrompt: StateFlow<YearTransitionPrompt?> = combine(
        _selectedGroup,
        academicCalendar,
        _allGroups,
        settingsRepository.yearTransitionSeenFlow
    ) { group, cal, groups, seen ->
        val today = Clock.System.now()
            .toLocalDateTime(TimeZone.currentSystemDefault()).date
        YearTransitionDetector.detect(
            today = today,
            currentGroup = group,
            calendar = cal,
            allGroups = groups,
            lastSeenYear = seen
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = null
    )

    init {
        // Перепланируем уведомления, если поменялись настройки или
        // расписание — чтобы пользователю не приходили старые/чужие.
        viewModelScope.launch {
            combine(
                settingsRepository.notificationSettingsFlow,
                _schedule,
                _weekType,
                _selectedGroup
            ) { notifSettings, sched, wt, group ->
                NotificationPlanner.reschedule(sched, wt, notifSettings, group)
            }.collect {}
        }

        viewModelScope.launch {
            // Достаём из кэша тип недели и календарь.
            _weekType.value = repository.getCachedWeekType()
            _weekCalendar.value = repository.getCachedWeekCalendar().orEmpty()
            val today = Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()).date
            // Календарь точнее, чем простой endpoint, — используем его,
            // если он у нас есть.
            if (_weekCalendar.value.isNotEmpty()) {
                val calType = repository.getWeekTypeFromCalendar(today, _weekCalendar.value)
                if (calType != WeekType.UNKNOWN) _weekType.value = calType
            }
            // Если ничего не удалось узнать — считаем «руками» (см.
            // fallbackWeekType). Иначе UI показывал бы одновременно
            // занятия и из числителя, и из знаменателя.
            if (_weekType.value == WeekType.UNKNOWN) {
                _weekType.value = fallbackWeekType(today)
            }
            // Кэш списка групп — нужен для подсказки о переходе на
            // следующий курс (year transition).
            _allGroups.value = repository.getCachedGroups().orEmpty()
            // Кэш расписания экзаменов.
            val cachedExams = repository.getCachedExamSchedule()
            if (cachedExams != null) _examState.value = cachedExams.state

            repository.selectedGroupFlow().collect { group ->
                _selectedGroup.value = group
                _isReady.value = true
                if (group != null) {
                    loadFromCacheOrFetch(group.id)
                }
            }
        }
    }

    /** Показывает расписание из кэша, а если кэша нет — идёт в сеть. */
    private suspend fun loadFromCacheOrFetch(groupId: Int) {
        val cached = repository.getCachedSchedule()
        if (cached != null && cached.group.id == groupId) {
            _schedule.value = cached.schedule
            _cachedAt.value = cached.cachedAt
            _error.value = null
            // Расписание экзаменов — то же самое: кэш или сеть.
            val cachedExams = repository.getCachedExamSchedule()
            if (cachedExams != null && cachedExams.groupId == groupId) {
                _examState.value = cachedExams.state
            } else {
                runCatching { _examState.value = repository.refreshExamSchedule(groupId) }
            }
            // Тип недели обновляем в фоне — чтобы при переходе с одной
            // недели на другую UI не висел на старом.
            refreshWeekTypeInBackground()
            // Авто-настройку учебного плана и календаря дёргаем при
            // КАЖДОЙ загрузке (а не только при cache-miss при первом
            // запуске). Зеркалит webapp/js/screens/schedule.js
            // loadAll(): если в кэше пустая заглушка от МАДИ — надо
            // попробовать ещё раз. Иначе пользователь так и будет
            // вечно видеть пустые экраны «Учебный план» и «Календарь».
            ensureAutoSetup(groupId)
            return
        }
        // Кэша нет — одна загрузка из сети.
        refreshFromNetwork(groupId, autoSetupCalendar = true)
    }

    /**
     * Помним, для какого groupId уже пробовали авто-настройку в
     * текущем процессе. Иначе тяжёлые походы к МАДИ полетели бы при
     * каждом вызове loadFromCacheOrFetch — а коллектор ScheduleViewModel
     * крутится постоянно из-за cachedExamScheduleFlow и обычных
     * emit'ов DataStore.
     */
    @Volatile private var autoSetupAttemptedForGroup: Int? = null

    /**
     * Фоновое fire-and-forget обновление авто-определённого учебного
     * плана и календаря — когда в кэше пусто (или лежит заглушка МАДИ).
     * Запускается ОДИН раз на groupId за жизнь процесса. Чтобы дёрнуть
     * заново, нужен либо перезапуск приложения, либо явный выбор
     * другой группы в настройках. Каждый шаг логируется отдельным
     * событием аналитики — в дашборде «Использование» по нему видно,
     * реально ли МАДИ нам отдаёт что-то осмысленное.
     */
    private fun ensureAutoSetup(groupId: Int) {
        if (autoSetupAttemptedForGroup == groupId) return
        val group = _selectedGroup.value ?: return
        autoSetupAttemptedForGroup = groupId
        viewModelScope.launch {
            runCatching {
                val cachedCal = calendarRepository.getCachedCalendar()
                if (!hasUsefulCalendar(cachedCal?.calendar)) {
                    if (cachedCal != null) runCatching { calendarRepository.clearCache() }
                    val ok = runCatching { calendarRepository.tryAutoSetup(group.name) }.getOrDefault(false)
                    reportAutoSetup("calendar", ok)
                }
            }
            runCatching {
                val cachedCur = curriculumRepository.getCachedCurriculum()
                if (!hasUsefulCurriculum(cachedCur?.curriculum)) {
                    if (cachedCur != null) runCatching { curriculumRepository.clearCache() }
                    val ok = runCatching { curriculumRepository.tryAutoSetup(group.name) }.getOrDefault(false)
                    reportAutoSetup("curriculum", ok)
                }
            }
        }
    }

    private fun reportAutoSetup(target: String, ok: Boolean) {
        runCatching {
            su.spyme.madieasy.di.AppDependencies.analytics.event(
                name = "auto_setup",
                extra = mapOf(
                    "source" to kotlinx.serialization.json.JsonPrimitive(target),
                    "outcome" to kotlinx.serialization.json.JsonPrimitive(if (ok) "ok" else "failed"),
                ),
            )
        }
    }

    /** Тихо обновляет тип недели и календарь в фоне, чтобы при смене недели UI не показывал старое значение. */
    private fun refreshWeekTypeInBackground() {
        viewModelScope.launch {
            try {
                _weekType.value = repository.refreshWeekType()
            } catch (_: Exception) { }
            try {
                val cal = repository.refreshWeekCalendar()
                _weekCalendar.value = cal
                val today = Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()).date
                val calType = repository.getWeekTypeFromCalendar(today, cal)
                if (calType != WeekType.UNKNOWN) _weekType.value = calType
            } catch (_: Exception) { }
            runCatching { refreshWidget() }
        }
    }

    /** Принудительный поход в сеть — за этим скрывается кнопка «Обновить» на тулбаре. */
    fun refresh() {
        val group = _selectedGroup.value ?: return
        viewModelScope.launch {
            refreshFromNetwork(group.id, autoSetupCalendar = false)
        }
    }

    private suspend fun refreshFromNetwork(groupId: Int, autoSetupCalendar: Boolean) {
        _isLoading.value = true
        _error.value = null
        try {
            val newType = repository.refreshWeekType()
            // Если сервер вернул UNKNOWN (а у нас уже было нормальное
            // значение), не затираем — лучше показать чуть устаревшее,
            // чем «не знаю».
            if (newType != WeekType.UNKNOWN) _weekType.value = newType
        } catch (_: Exception) { }

        try {
            val cal = repository.refreshWeekCalendar()
            _weekCalendar.value = cal
            val today = Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()).date
            val calType = repository.getWeekTypeFromCalendar(today, cal)
            if (calType != WeekType.UNKNOWN) _weekType.value = calType
        } catch (_: Exception) { }

        // Если оба источника не сработали и у нас по-прежнему UNKNOWN —
        // считаем тип недели «руками» из даты (см. fallbackWeekType).
        if (_weekType.value == WeekType.UNKNOWN) {
            val today = Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()).date
            _weekType.value = fallbackWeekType(today)
        }

        var scheduleError: Exception? = null
        try {
            _schedule.value = repository.refreshSchedule(groupId)
            _cachedAt.value = null
        } catch (e: Exception) {
            scheduleError = e
        }

        try {
            _examState.value = repository.refreshExamSchedule(groupId)
        } catch (_: Exception) { }

        if (scheduleError != null) {
            val cached = repository.getCachedSchedule()
            if (cached != null) {
                _schedule.value = cached.schedule
                _cachedAt.value = cached.cachedAt
            } else {
                _error.value = scheduleError.message ?: "Ошибка загрузки"
            }
        }
        _isLoading.value = false

        // Обновляем виджет на главном экране — данные расписания
        // только что поменялись.
        runCatching { refreshWidget() }

        if (autoSetupCalendar) {
            // Дёргаем тот же `ensureAutoSetup`, что и в ветке с кэшем —
            // чтобы понятие «пусто» определялось в одном месте.
            ensureAutoSetup(groupId)
        }
    }

    private fun hasUsefulCalendar(c: AcademicCalendar?): Boolean =
        c != null && (c.semesters.isNotEmpty() || c.meta.standard.isNotEmpty())

    private fun hasUsefulCurriculum(c: Curriculum?): Boolean =
        c != null && (c.disciplines.isNotEmpty() || c.meta.standard.isNotEmpty())

    /** Пользователь согласился — переключаемся на группу следующего курса. */
    fun acceptYearTransition(prompt: YearTransitionPrompt.NextCourse) {
        viewModelScope.launch {
            settingsRepository.markYearTransitionSeen(prompt.academicYear)
            // Сбрасываем кэш календаря — иначе авто-определение
            // продолжит подтягивать данные за прошлый учебный год.
            calendarRepository.clearCache()
            repository.saveSelectedGroup(prompt.nextGroup)
        }
    }

    /** Помечаем подсказку как просмотренную для текущего учебного года. */
    fun dismissYearTransition(prompt: YearTransitionPrompt) {
        val year = when (prompt) {
            is YearTransitionPrompt.NextCourse -> prompt.academicYear
            is YearTransitionPrompt.Graduation -> prompt.academicYear
        }
        viewModelScope.launch {
            settingsRepository.markYearTransitionSeen(year)
        }
    }

    /**
     * Считает тип недели «руками», когда ни endpoint, ни календарь не
     * помогли. Якорь — 1 сентября, считается неделей 1 (числитель).
     * Дальше отсчитываем целые недели (от понедельника) до нужной
     * даты и смотрим чётность. Это лучше, чем разом показать и
     * числитель, и знаменатель.
     */
    private fun fallbackWeekType(date: LocalDate): WeekType {
        val academicYear = if (date.monthNumber >= 9) date.year else date.year - 1
        val sep1 = LocalDate(academicYear, 9, 1)
        val mondayOfSep1 = sep1.minus(sep1.dayOfWeek.isoDayNumber - 1, DateTimeUnit.DAY)
        val mondayOfDate = date.minus(date.dayOfWeek.isoDayNumber - 1, DateTimeUnit.DAY)
        val weeks = mondayOfSep1.daysUntil(mondayOfDate) / 7
        return if (weeks % 2 == 0) WeekType.NUMERATOR else WeekType.DENOMINATOR
    }
}
