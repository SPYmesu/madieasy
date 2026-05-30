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
