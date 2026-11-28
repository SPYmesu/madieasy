package su.spyme.madieasy.ui.appearance

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import su.spyme.madieasy.data.model.AppLanguage
import su.spyme.madieasy.data.model.AppSettings
import su.spyme.madieasy.data.model.CustomThemeColors
import su.spyme.madieasy.data.model.ThemeMode
import su.spyme.madieasy.data.repository.SettingsRepository
import su.spyme.madieasy.BuildInfo
import su.spyme.madieasy.copyText
import su.spyme.madieasy.ui.theme.ThemePreset
import su.spyme.madieasy.ui.theme.ThemeShare

class AppearanceViewModel(
    private val settingsRepository: SettingsRepository
) : ViewModel() {

    val settings: StateFlow<AppSettings> = settingsRepository.settings.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = AppSettings()
    )

    val customColors: StateFlow<CustomThemeColors> = settingsRepository.customColorsFlow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = CustomThemeColors()
    )

    fun setTheme(mode: ThemeMode) {
        viewModelScope.launch { settingsRepository.setThemeMode(mode) }
    }

    fun setLanguage(lang: AppLanguage) {
        viewModelScope.launch { settingsRepository.setLanguage(lang) }
    }

    fun setWinterDecor(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setWinterDecor(enabled) }
    }

    fun setCustomColors(colors: CustomThemeColors) {
        viewModelScope.launch { settingsRepository.setCustomColors(colors) }
    }

    /** Готовая тема — это просто палитра для режима «Своя». */
    fun applyPreset(preset: ThemePreset) {
        viewModelScope.launch {
            settingsRepository.setCustomColors(preset.colors)
            settingsRepository.setThemeMode(ThemeMode.CUSTOM)
        }
    }

    fun copyTheme() = copyText(ThemeShare.encode(customColors.value, BuildInfo.VERSION_NAME))

    /** Применяет тему из вставленного текста; false — текст не тема. */
    fun pasteTheme(text: String): Boolean {
        val colors = ThemeShare.decode(text) ?: return false
        viewModelScope.launch {
            settingsRepository.setCustomColors(colors)
            settingsRepository.setThemeMode(ThemeMode.CUSTOM)
        }
        return true
    }

    fun resetCustomColors() {
        viewModelScope.launch { settingsRepository.setCustomColors(CustomThemeColors()) }
    }
}
