package su.spyme.madieasy.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import su.spyme.madieasy.data.model.CustomThemeColors
import su.spyme.madieasy.data.model.ThemeMode

/**
 * Собирает Material 3 [ColorScheme] из общей палитры [CustomThemeColors].
 * Эта же палитра при сборке сериализуется в JSON для Telegram WebApp,
 * так что любая правка цветов прилетит и на мобилку, и в WebApp.
 * Источник палитры — `DefaultThemeColors` в :shared, см. также
 * `webapp/README.md`.
 */
fun CustomThemeColors.toColorScheme(dark: Boolean = true): ColorScheme = if (dark) {
    darkColorScheme(
        primary = Color(primary),
        onPrimary = Color(onPrimary),
        primaryContainer = Color(primaryContainer),
        onPrimaryContainer = Color(onPrimaryContainer),
        secondary = Color(secondary),
        onSecondary = Color(onSecondary),
        secondaryContainer = Color(secondaryContainer),
        onSecondaryContainer = Color(onSecondaryContainer),
        tertiary = Color(tertiary),
        onTertiary = Color(onTertiary),
        tertiaryContainer = Color(tertiaryContainer),
        onTertiaryContainer = Color(onTertiaryContainer),
        error = Color(error),
        onError = Color(onError),
        background = Color(background),
        onBackground = Color(onBackground),
        surface = Color(surface),
        onSurface = Color(onSurface),
        surfaceVariant = Color(surfaceVariant),
        onSurfaceVariant = Color(onSurfaceVariant),
        outline = Color(outline),
        outlineVariant = Color(outlineVariant),
        inverseSurface = Color(onBackground),
        inverseOnSurface = Color(background),
    )
} else {
    lightColorScheme(
        primary = Color(primary),
        onPrimary = Color(onPrimary),
        primaryContainer = Color(primaryContainer),
        onPrimaryContainer = Color(onPrimaryContainer),
        secondary = Color(secondary),
        onSecondary = Color(onSecondary),
        secondaryContainer = Color(secondaryContainer),
        onSecondaryContainer = Color(onSecondaryContainer),
        tertiary = Color(tertiary),
        onTertiary = Color(onTertiary),
        tertiaryContainer = Color(tertiaryContainer),
        onTertiaryContainer = Color(onTertiaryContainer),
        error = Color(error),
        onError = Color(onError),
        background = Color(background),
        onBackground = Color(onBackground),
        surface = Color(surface),
        onSurface = Color(onSurface),
        surfaceVariant = Color(surfaceVariant),
        onSurfaceVariant = Color(onSurfaceVariant),
        outline = Color(outline),
        outlineVariant = Color(outlineVariant),
        inverseSurface = Color(onBackground),
        inverseOnSurface = Color(background),
    )
}

@Composable
fun MadiEasyTheme(
    themeMode: ThemeMode = ThemeMode.DARK,
    customColors: CustomThemeColors? = null,
    content: @Composable () -> Unit
) {
    val colorScheme = when (themeMode) {
        ThemeMode.SYSTEM -> if (isSystemInDarkTheme())
            DefaultThemeColors.Dark.toColorScheme(dark = true)
        else
            DefaultThemeColors.Light.toColorScheme(dark = false)
        ThemeMode.DARK -> DefaultThemeColors.Dark.toColorScheme(dark = true)
        ThemeMode.LIGHT -> DefaultThemeColors.Light.toColorScheme(dark = false)
        ThemeMode.CUSTOM -> customColors?.let { it.toColorScheme(dark = it.isDark()) }
            ?: DefaultThemeColors.Dark.toColorScheme(dark = true)
    }
    MaterialTheme(
        colorScheme = colorScheme,
        content = content
    )
}
