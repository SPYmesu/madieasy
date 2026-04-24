package su.spyme.madieasy.data.repository

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import su.spyme.madieasy.data.model.AppLanguage
import su.spyme.madieasy.data.model.AppSettings
import su.spyme.madieasy.data.model.CustomThemeColors
import su.spyme.madieasy.data.model.NotificationSettings
import su.spyme.madieasy.data.model.ThemeMode

class SettingsRepository(
    private val dataStore: DataStore<Preferences>
) {
    companion object {
        private val THEME_MODE = stringPreferencesKey("theme_mode")
        private val LANGUAGE = stringPreferencesKey("language")
        private val YEAR_TRANSITION_SEEN = stringPreferencesKey("year_transition_seen")
        private val CUSTOM_THEME_COLORS = stringPreferencesKey("custom_theme_colors")
        private val NOTIFICATION_SETTINGS = stringPreferencesKey("notification_settings")
    }

    private val json = Json { ignoreUnknownKeys = true }

    val settings: Flow<AppSettings> = dataStore.data.map { prefs ->
        val themeMode = prefs[THEME_MODE]?.let {
            runCatching { ThemeMode.valueOf(it) }.getOrNull()
        } ?: ThemeMode.DARK
        val language = AppLanguage.fromCode(prefs[LANGUAGE])
        AppSettings(themeMode = themeMode, language = language)
    }

    suspend fun setThemeMode(mode: ThemeMode) {
        dataStore.edit { it[THEME_MODE] = mode.name }
    }

    suspend fun setLanguage(lang: AppLanguage) {
        dataStore.edit { it[LANGUAGE] = lang.code }
    }

    val yearTransitionSeenFlow: Flow<String?> = dataStore.data.map { it[YEAR_TRANSITION_SEEN] }

    suspend fun getYearTransitionSeen(): String? =
        dataStore.data.first()[YEAR_TRANSITION_SEEN]

    suspend fun markYearTransitionSeen(year: String) {
        dataStore.edit { it[YEAR_TRANSITION_SEEN] = year }
    }

    val customColorsFlow: Flow<CustomThemeColors> = dataStore.data.map { prefs ->
        val raw = prefs[CUSTOM_THEME_COLORS] ?: return@map CustomThemeColors()
        runCatching { json.decodeFromString<CustomThemeColors>(raw) }.getOrDefault(CustomThemeColors())
    }

    suspend fun setCustomColors(colors: CustomThemeColors) {
        dataStore.edit { it[CUSTOM_THEME_COLORS] = json.encodeToString(colors) }
    }

    val notificationSettingsFlow: Flow<NotificationSettings> = dataStore.data.map { prefs ->
        val raw = prefs[NOTIFICATION_SETTINGS] ?: return@map NotificationSettings()
        runCatching { json.decodeFromString<NotificationSettings>(raw) }.getOrDefault(NotificationSettings())
    }

    suspend fun setNotificationSettings(settings: NotificationSettings) {
        dataStore.edit { it[NOTIFICATION_SETTINGS] = json.encodeToString(settings) }
    }
}
