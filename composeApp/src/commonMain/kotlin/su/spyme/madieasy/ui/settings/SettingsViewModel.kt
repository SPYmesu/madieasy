package su.spyme.madieasy.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import su.spyme.madieasy.di.AppDependencies
import su.spyme.madieasy.data.model.AppLanguage
import su.spyme.madieasy.data.model.AppSettings
import su.spyme.madieasy.data.model.CachedCalendar
import su.spyme.madieasy.data.model.CachedCurriculum
import su.spyme.madieasy.data.model.ExamScheduleState
import su.spyme.madieasy.data.model.NotificationSettings
import su.spyme.madieasy.data.model.Group
import su.spyme.madieasy.data.model.ThemeMode
import su.spyme.madieasy.data.repository.CalendarRepository
import su.spyme.madieasy.data.repository.CurriculumRepository
import su.spyme.madieasy.data.repository.ScheduleRepository
import su.spyme.madieasy.data.repository.SettingsRepository

class SettingsViewModel(
    private val settingsRepository: SettingsRepository,
    private val scheduleRepository: ScheduleRepository,
    private val calendarRepository: CalendarRepository,
    private val curriculumRepository: CurriculumRepository
) : ViewModel() {

    val settings: StateFlow<AppSettings> = settingsRepository.settings.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = AppSettings()
    )

    val selectedGroup: StateFlow<Group?> = scheduleRepository.selectedGroupFlow().stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = null
    )

    val cachedCalendar: StateFlow<CachedCalendar?> = calendarRepository.cachedCalendarFlow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = null
    )

    val cachedCurriculum: StateFlow<CachedCurriculum?> = curriculumRepository.cachedCurriculumFlow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = null
    )

    private val _examState = kotlinx.coroutines.flow.MutableStateFlow<ExamScheduleState?>(null)
    val examState: StateFlow<ExamScheduleState?> = _examState

    init {
        viewModelScope.launch {
            _examState.value = scheduleRepository.getCachedExamSchedule()?.state
        }
    }

    val notificationSettings: StateFlow<NotificationSettings> =
        settingsRepository.notificationSettingsFlow.stateIn(
            scope = viewModelScope,
            started = SharingStarted.Eagerly,
            initialValue = NotificationSettings()
        )

    val shareAnalytics: StateFlow<Boolean> = settingsRepository.shareAnalyticsFlow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = true,
    )

    /** Состояние формы «Сообщить об ошибке»: null — ничего не отправляли. */
    enum class BugReportState { SENDING, SENT, FAILED }

    private val _bugReportState = kotlinx.coroutines.flow.MutableStateFlow<BugReportState?>(null)
    val bugReportState: StateFlow<BugReportState?> = _bugReportState

    fun resetBugReportState() {
        _bugReportState.value = null
    }

    /** Отправляет обращение из формы «Сообщить об ошибке». */
    fun sendBugReport(text: String, attachDiagnostics: Boolean, contact: String) {
        viewModelScope.launch {
            _bugReportState.value = BugReportState.SENDING
            val diagnostics = if (attachDiagnostics) {
                runCatching { collectDiagnostics() }.getOrNull()
            } else null
            val ok = AppDependencies.analytics.reportBug(text, diagnostics, screen = "Settings", contact = contact)
            _bugReportState.value = if (ok) BugReportState.SENT else BugReportState.FAILED
        }
    }

    /**
     * Обезличенный снимок состояния приложения строками `ключ=значение`.
     * Зеркалит `collectDiagnostics()` из webapp (webapp/js/bug-report.js).
     * Ничего, что указывает на конкретного человека, сюда не попадает.
     */
    private suspend fun collectDiagnostics(): String {
        val lines = mutableListOf<String>()
        fun put(key: String, value: Any?) {
            val text = value?.toString().orEmpty()
            if (text.isNotEmpty()) lines += "$key=$text"
        }

        put("app", "${su.spyme.madieasy.getAppVersion()} (${su.spyme.madieasy.getAppBuildNumber()})")
        put("platform", su.spyme.madieasy.getPlatformName())
        put("device", su.spyme.madieasy.screenMetrics())
        put("net", su.spyme.madieasy.networkType())

        val appSettings = settings.value
        put("lang", appSettings.language.code)
        put("theme", appSettings.themeMode.name)
        put("analytics", AppDependencies.analytics.isEnabled())

        val notif = notificationSettings.value
        put("notifications", "first=${notif.firstLessonEnabled}/${notif.firstLessonMinutes} " +
            "gap=${notif.afterGapEnabled}/${notif.afterGapMinutes}")

        put("subject", when (val subject = scheduleRepository.getSelectedSubject()) {
            is su.spyme.madieasy.data.model.ScheduleSubject.FullTimeGroup ->
                "group ${subject.name} (${subject.id})"
            is su.spyme.madieasy.data.model.ScheduleSubject.ExtramuralGroup ->
                "extramural ${subject.name}"
            is su.spyme.madieasy.data.model.ScheduleSubject.Teacher ->
                "teacher ${subject.displayName}"
            null -> "none"
        })

        val cachedSchedule = scheduleRepository.getCachedSchedule()
        put("schedule", cachedSchedule?.let {
            "group=${it.group.id} days=${it.schedule.days.size} cachedAt=${it.cachedAt}"
        } ?: "none")
        put("weekType", scheduleRepository.getCachedWeekType().name)
        put("weekCalendar", scheduleRepository.getCachedWeekCalendar()?.size ?: 0)

        put("calendar", cachedCalendar.value?.let {
            "year=${it.calendar.meta.year} course=${it.calendar.meta.course} " +
                "semesters=${it.calendar.semesters.size} yearId=${it.selection.yearId}"
        } ?: "none")
        put("curriculum", cachedCurriculum.value?.let {
            "year=${it.curriculum.meta.year} disciplines=${it.curriculum.disciplines.size} " +
                "yearId=${it.selection.yearId}"
        } ?: "none")
        put("autoSetupGroup", runCatching { settingsRepository.getAutoSetupGroup() }.getOrNull() ?: "none")

        return lines.joinToString("\n")
    }

    fun setNotificationSettings(settings: NotificationSettings) {
        viewModelScope.launch { settingsRepository.setNotificationSettings(settings) }
    }

    fun setTheme(mode: ThemeMode) {
        viewModelScope.launch { settingsRepository.setThemeMode(mode) }
    }

    fun setLanguage(lang: AppLanguage) {
        viewModelScope.launch { settingsRepository.setLanguage(lang) }
    }

    fun setShareAnalytics(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.setShareAnalytics(enabled)
            val analytics = AppDependencies.analytics
            val extra = mapOf<String, JsonElement>("enabled" to JsonPrimitive(enabled))
            if (enabled) {
                analytics.enable()
                analytics.event(name = "share_analytics_changed", screen = "Settings", extra = extra)
                analytics.flushNow()
            } else {
                analytics.event(name = "share_analytics_changed", screen = "Settings", extra = extra)
                analytics.flushNow()
                analytics.disable()
            }
        }
    }
}
