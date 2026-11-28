package su.spyme.madieasy.data.repository

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString
import su.spyme.madieasy.data.model.AppLanguage
import su.spyme.madieasy.data.model.AppSettings
import su.spyme.madieasy.data.model.CenterAction
import su.spyme.madieasy.data.model.CustomThemeColors
import su.spyme.madieasy.data.model.NotificationSettings
import su.spyme.madieasy.data.model.ThemeMode

class SettingsRepository(
    private val dataStore: DataStore<Preferences>
) {
    companion object {
        private val THEME_MODE = stringPreferencesKey("theme_mode")
        private val LANGUAGE = stringPreferencesKey("language")
        private val CENTER_ACTION = stringPreferencesKey("center_action")
        private val YEAR_TRANSITION_SEEN = stringPreferencesKey("year_transition_seen")
        private val CUSTOM_THEME_COLORS = stringPreferencesKey("custom_theme_colors")
        private val NOTIFICATION_SETTINGS = stringPreferencesKey("notification_settings")
        private val ANONYMOUS_ID = stringPreferencesKey("anonymous_id")
        private val SHARE_ANALYTICS = booleanPreferencesKey("share_analytics")
        private val AUTO_SETUP_GROUP = stringPreferencesKey("auto_setup_group")
        private val WINTER_DECOR = booleanPreferencesKey("winter_decor")
    }

    val settings: Flow<AppSettings> = dataStore.data.map { prefs ->
        val themeMode = prefs[THEME_MODE]?.let {
            runCatching { ThemeMode.valueOf(it) }.getOrNull()
        } ?: ThemeMode.DARK
        val language = AppLanguage.fromCode(prefs[LANGUAGE])
        val centerAction = prefs[CENTER_ACTION]?.let {
            runCatching { CenterAction.valueOf(it) }.getOrNull()
        } ?: CenterAction.TEACHER
        AppSettings(
            themeMode = themeMode, language = language, centerAction = centerAction,
            winterDecor = prefs[WINTER_DECOR] ?: true,
        )
    }

    suspend fun setThemeMode(mode: ThemeMode) {
        dataStore.edit { it[THEME_MODE] = mode.name }
    }

    suspend fun setLanguage(lang: AppLanguage) {
        dataStore.edit { it[LANGUAGE] = lang.code }
    }

    suspend fun setCenterAction(action: CenterAction) {
        dataStore.edit { it[CENTER_ACTION] = action.name }
    }

    suspend fun setWinterDecor(enabled: Boolean) {
        dataStore.edit { it[WINTER_DECOR] = enabled }
    }

    val yearTransitionSeenFlow: Flow<String?> = dataStore.data.map { it[YEAR_TRANSITION_SEEN] }

    suspend fun markYearTransitionSeen(year: String) {
        dataStore.edit { it[YEAR_TRANSITION_SEEN] = year }
    }

    /**
     * Имя группы, под которую собраны кэши учебного плана и графика.
     * План и график зависят от курса, а курс меняется вместе с группой,
     * поэтому кэш от другой группы — всегда чужой учебный год, даже
     * когда сам по себе он заполнен.
     */
    suspend fun getAutoSetupGroup(): String? =
        dataStore.data.first()[AUTO_SETUP_GROUP]

    suspend fun setAutoSetupGroup(groupName: String) {
        dataStore.edit { it[AUTO_SETUP_GROUP] = groupName }
    }

    val customColorsFlow: Flow<CustomThemeColors> =
        dataStore.data.map { it.decode<CustomThemeColors>(CUSTOM_THEME_COLORS) ?: CustomThemeColors() }

    suspend fun setCustomColors(colors: CustomThemeColors) {
        dataStore.edit { it[CUSTOM_THEME_COLORS] = repoJson.encodeToString(colors) }
    }

    val notificationSettingsFlow: Flow<NotificationSettings> =
        dataStore.data.map { it.decode<NotificationSettings>(NOTIFICATION_SETTINGS) ?: NotificationSettings() }

    suspend fun setNotificationSettings(settings: NotificationSettings) {
        dataStore.edit { it[NOTIFICATION_SETTINGS] = repoJson.encodeToString(settings) }
    }

    /**
     * Возвращает анонимный id устройства. При первом вызове сам генерит
     * новый и сохраняет в DataStore. Никаких персональных данных тут
     * нет — это просто `kotlin.uuid.Uuid.random()`, криптографически
     * случайный, по нему ничего нельзя сопоставить с пользователем
     * снаружи устройства.
     */
    @OptIn(ExperimentalUuidApi::class)
    suspend fun getOrCreateAnonymousId(): String {
        val existing = dataStore.data.first()[ANONYMOUS_ID]
        if (existing != null) return existing
        val fresh = Uuid.random().toString()
        dataStore.edit { it[ANONYMOUS_ID] = fresh }
        return fresh
    }

    /** По умолчанию `true` — opt-in. Отключить можно в Настройки → Конфиденциальность. */
    val shareAnalyticsFlow: Flow<Boolean> = dataStore.data.map { it[SHARE_ANALYTICS] ?: true }

    suspend fun getShareAnalytics(): Boolean =
        dataStore.data.first()[SHARE_ANALYTICS] ?: true

    suspend fun setShareAnalytics(enabled: Boolean) {
        dataStore.edit { it[SHARE_ANALYTICS] = enabled }
    }
}
