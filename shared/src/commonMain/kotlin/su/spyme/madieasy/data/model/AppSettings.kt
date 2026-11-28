package su.spyme.madieasy.data.model

import kotlinx.serialization.Serializable

@Serializable
enum class ThemeMode {
    SYSTEM,
    LIGHT,
    DARK,
    CUSTOM
}

@Serializable
enum class AppLanguage(val code: String) {
    RU("ru"),
    EN("en"),
    AR("ar"),
    FR("fr"),
    PT("pt");

    companion object {
        fun fromCode(code: String?): AppLanguage =
            entries.firstOrNull { it.code == code } ?: RU
    }
}

/** Что открывает кнопка в центре нижней панели — выбирает пользователь. */
@Serializable
enum class CenterAction {
    TEACHER,
    ROOM,
    CURRICULUM,
    EXAMS,
    COMPARE,
    APPEARANCE,
    NEWS
}

@Serializable
data class AppSettings(
    val themeMode: ThemeMode = ThemeMode.DARK,
    val language: AppLanguage = AppLanguage.RU,
    val centerAction: CenterAction = CenterAction.TEACHER,
    /** Снег и гирлянда в расписании в сезон (ui/winter). */
    val winterDecor: Boolean = true
)

@Serializable
data class CustomThemeColors(
    val primary: Long = 0xFF5B9BD5,
    val onPrimary: Long = 0xFFFFFFFF.toLong(),
    val primaryContainer: Long = 0xFF274C75,
    val onPrimaryContainer: Long = 0xFFCDE3F8.toLong(),
    val secondary: Long = 0xFF4CAF50,
    val onSecondary: Long = 0xFFFFFFFF.toLong(),
    val secondaryContainer: Long = 0xFF1B3A1B,
    val onSecondaryContainer: Long = 0xFFA5D6A7.toLong(),
    val tertiary: Long = 0xFFFF9800.toLong(),
    val onTertiary: Long = 0xFFFFFFFF.toLong(),
    val tertiaryContainer: Long = 0xFF3E2723,
    val onTertiaryContainer: Long = 0xFFFFCC80.toLong(),
    val error: Long = 0xFFE57373.toLong(),
    val onError: Long = 0xFFFFFFFF.toLong(),
    val background: Long = 0xFF0F0F0F,
    val onBackground: Long = 0xFFE8E8E8.toLong(),
    val surface: Long = 0xFF1A1A1A,
    val onSurface: Long = 0xFFE8E8E8.toLong(),
    val surfaceVariant: Long = 0xFF252525,
    val onSurfaceVariant: Long = 0xFFB0B0B0.toLong(),
    val outline: Long = 0xFF404040,
    val outlineVariant: Long = 0xFF303030
)
