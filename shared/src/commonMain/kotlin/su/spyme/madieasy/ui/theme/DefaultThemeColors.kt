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

    /** Тёмная тема — это значения по умолчанию [CustomThemeColors]. */
    val Dark = CustomThemeColors()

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
