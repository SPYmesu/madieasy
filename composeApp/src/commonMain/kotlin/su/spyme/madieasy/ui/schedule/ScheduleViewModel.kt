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
        // Reschedule notifications when settings or schedule change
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
            // Read cached week type + calendar
            _weekType.value = repository.getCachedWeekType()
            _weekCalendar.value = repository.getCachedWeekCalendar().orEmpty()
            val today = Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()).date
            // Use week calendar for more precise type if available
            if (_weekCalendar.value.isNotEmpty()) {
                val calType = repository.getWeekTypeFromCalendar(today, _weekCalendar.value)
                if (calType != WeekType.UNKNOWN) _weekType.value = calType
            }
            // Math fallback so the UI never shows both numerator+denominator at the same time
            if (_weekType.value == WeekType.UNKNOWN) {
                _weekType.value = fallbackWeekType(today)
            }
            // Cached groups list (used for the year transition prompt)
            _allGroups.value = repository.getCachedGroups().orEmpty()
            // Cached exam schedule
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

    /** Show cached schedule if any; otherwise fetch from network. */
    private suspend fun loadFromCacheOrFetch(groupId: Int) {
        val cached = repository.getCachedSchedule()
        if (cached != null && cached.group.id == groupId) {
            _schedule.value = cached.schedule
            _cachedAt.value = cached.cachedAt
            _error.value = null
            // Same for exams
            val cachedExams = repository.getCachedExamSchedule()
            if (cachedExams != null && cachedExams.groupId == groupId) {
                _examState.value = cachedExams.state
            } else {
                runCatching { _examState.value = repository.refreshExamSchedule(groupId) }
            }
            // Refresh week type in background so it doesn't stay stale across weeks
            refreshWeekTypeInBackground()
            return
        }
        // No cache yet — fetch once
        refreshFromNetwork(groupId, autoSetupCalendar = true)
    }

    /** Silently refresh week type + calendar so parity doesn't stay stale across weeks. */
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

    /** Force network refresh (used by toolbar refresh button). */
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
            // Don't overwrite a known type with UNKNOWN if the server hiccupped
            if (newType != WeekType.UNKNOWN) _weekType.value = newType
        } catch (_: Exception) { }

        try {
            val cal = repository.refreshWeekCalendar()
            _weekCalendar.value = cal
            val today = Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()).date
            val calType = repository.getWeekTypeFromCalendar(today, cal)
            if (calType != WeekType.UNKNOWN) _weekType.value = calType
        } catch (_: Exception) { }

        // If both endpoints failed and we still have UNKNOWN, fall back to a math estimate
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

        // Update home screen widget
        runCatching { refreshWidget() }

        if (autoSetupCalendar) {
            val group = _selectedGroup.value
            if (group != null) {
                // Earlier MADI responses sometimes left an *empty placeholder* in the
                // cache (no semesters / no disciplines, just meta blanks). The old
                // `getCachedX() == null` check treated those as "configured" and
                // never re-ran auto-setup — that's the bug we already fixed in
                // webapp/js/screens/schedule.js (hasUsefulCalendar / Curriculum).
                // Same fix here.
                val cachedCal = calendarRepository.getCachedCalendar()
                if (!hasUsefulCalendar(cachedCal?.calendar)) {
                    if (cachedCal != null) runCatching { calendarRepository.clearCache() }
                    runCatching { calendarRepository.tryAutoSetup(group.name) }
                }
                val cachedCur = curriculumRepository.getCachedCurriculum()
                if (!hasUsefulCurriculum(cachedCur?.curriculum)) {
                    if (cachedCur != null) runCatching { curriculumRepository.clearCache() }
                    runCatching { curriculumRepository.tryAutoSetup(group.name) }
                }
            }
        }
    }

    private fun hasUsefulCalendar(c: AcademicCalendar?): Boolean =
        c != null && (c.semesters.isNotEmpty() || c.meta.standard.isNotEmpty())

    private fun hasUsefulCurriculum(c: Curriculum?): Boolean =
        c != null && (c.disciplines.isNotEmpty() || c.meta.standard.isNotEmpty())

    /** Accept the suggestion and switch to the next-course group. */
    fun acceptYearTransition(prompt: YearTransitionPrompt.NextCourse) {
        viewModelScope.launch {
            settingsRepository.markYearTransitionSeen(prompt.academicYear)
            // Reset cached calendar so auto-detect can pick the new year
            calendarRepository.clearCache()
            repository.saveSelectedGroup(prompt.nextGroup)
        }
    }

    /** Mark the prompt as seen for the current academic year. */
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
     * Math fallback: 1 September is week 1 (numerator). Counts whole weeks
     * (Mon-anchored) since that anchor and returns parity. Used when both the
     * server's week-type endpoint and the week calendar fail or return UNKNOWN —
     * better than showing every numerator+denominator lesson at once.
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
