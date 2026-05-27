package su.spyme.madieasy.ui.theme

import su.spyme.madieasy.data.model.CustomThemeColors

/**
 * Единое место с дефолтными Material 3 цветами для светлой и тёмной
 * тем. Используется и мобильным приложением, и Telegram WebApp'ом.
 * Значения один-в-один повторяют `Theme.kt` из composeApp — поправил
 * здесь, после ребилда подхватится и на мобилке, и в WebApp. Подробно
 * про связку — в `webapp/README.md`.
 */
object DefaultThemeColors {

    val Dark = CustomThemeColors(
        primary = 0xFF5B9BD5,
        onPrimary = 0xFFFFFFFF.toLong(),
        primaryContainer = 0xFF274C75,
        onPrimaryContainer = 0xFFCDE3F8.toLong(),

        secondary = 0xFF4CAF50,
        onSecondary = 0xFFFFFFFF.toLong(),
        secondaryContainer = 0xFF1B3A1B,
        onSecondaryContainer = 0xFFA5D6A7.toLong(),

        tertiary = 0xFFFF9800.toLong(),
        onTertiary = 0xFFFFFFFF.toLong(),
        tertiaryContainer = 0xFF3E2723,
        onTertiaryContainer = 0xFFFFCC80.toLong(),

        error = 0xFFE57373.toLong(),
        onError = 0xFFFFFFFF.toLong(),

        background = 0xFF0F0F0F,
        onBackground = 0xFFE8E8E8.toLong(),

        surface = 0xFF1A1A1A,
        onSurface = 0xFFE8E8E8.toLong(),
        surfaceVariant = 0xFF252525,
        onSurfaceVariant = 0xFFB0B0B0.toLong(),

        outline = 0xFF404040,
        outlineVariant = 0xFF303030,
    )

    val Light = CustomThemeColors(
        primary = 0xFF2D6BA8,
        onPrimary = 0xFFFFFFFF.toLong(),
        primaryContainer = 0xFFCDE3F8.toLong(),
        onPrimaryContainer = 0xFF0E2B47,

        secondary = 0xFF388E3C,
        onSecondary = 0xFFFFFFFF.toLong(),
        secondaryContainer = 0xFFC8E6C9.toLong(),
        onSecondaryContainer = 0xFF1B3A1B,

        tertiary = 0xFFE65100.toLong(),
        onTertiary = 0xFFFFFFFF.toLong(),
        tertiaryContainer = 0xFFFFE0B2.toLong(),
        onTertiaryContainer = 0xFF3E2723,

        error = 0xFFD32F2F.toLong(),
        onError = 0xFFFFFFFF.toLong(),

        background = 0xFFF7F8FA.toLong(),
        onBackground = 0xFF1A1A1A,

        surface = 0xFFFFFFFF.toLong(),
        onSurface = 0xFF1A1A1A,
        surfaceVariant = 0xFFEDEFF2.toLong(),
        onSurfaceVariant = 0xFF50545C,

        outline = 0xFFBFC4CC.toLong(),
        outlineVariant = 0xFFD9DCE0.toLong(),
    )
}
