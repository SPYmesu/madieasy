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

private val MadiBlue = Color(0xFF5B9BD5)
private val MadiBlueDark = Color(0xFF2D6BA8)
private val MadiGreen = Color(0xFF4CAF50)
private val MadiOrange = Color(0xFFFF9800)
private val MadiRed = Color(0xFFE57373)

private val DarkColorScheme = darkColorScheme(
    primary = MadiBlue,
    onPrimary = Color.White,
    primaryContainer = Color(0xFF274C75),
    onPrimaryContainer = Color(0xFFCDE3F8),

    secondary = MadiGreen,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFF1B3A1B),
    onSecondaryContainer = Color(0xFFA5D6A7),

    tertiary = MadiOrange,
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFF3E2723),
    onTertiaryContainer = Color(0xFFFFCC80),

    error = MadiRed,
    onError = Color.White,

    background = Color(0xFF0F0F0F),
    onBackground = Color(0xFFE8E8E8),

    surface = Color(0xFF1A1A1A),
    onSurface = Color(0xFFE8E8E8),
    surfaceVariant = Color(0xFF252525),
    onSurfaceVariant = Color(0xFFB0B0B0),

    outline = Color(0xFF404040),
    outlineVariant = Color(0xFF303030),

    inverseSurface = Color(0xFFE8E8E8),
    inverseOnSurface = Color(0xFF1A1A1A),
)

private val LightColorScheme = lightColorScheme(
    primary = MadiBlueDark,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFCDE3F8),
    onPrimaryContainer = Color(0xFF0E2B47),

    secondary = Color(0xFF388E3C),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFC8E6C9),
    onSecondaryContainer = Color(0xFF1B3A1B),

    tertiary = Color(0xFFE65100),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFFFE0B2),
    onTertiaryContainer = Color(0xFF3E2723),

    error = Color(0xFFD32F2F),
    onError = Color.White,

    background = Color(0xFFF7F8FA),
    onBackground = Color(0xFF1A1A1A),

    surface = Color.White,
    onSurface = Color(0xFF1A1A1A),
    surfaceVariant = Color(0xFFEDEFF2),
    onSurfaceVariant = Color(0xFF50545C),

    outline = Color(0xFFBFC4CC),
    outlineVariant = Color(0xFFD9DCE0),

    inverseSurface = Color(0xFF1A1A1A),
    inverseOnSurface = Color(0xFFF7F8FA),
)

fun CustomThemeColors.toColorScheme(): ColorScheme = darkColorScheme(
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

@Composable
fun MadiEasyTheme(
    themeMode: ThemeMode = ThemeMode.DARK,
    customColors: CustomThemeColors? = null,
    content: @Composable () -> Unit
) {
    val colorScheme = when (themeMode) {
        ThemeMode.SYSTEM -> if (isSystemInDarkTheme()) DarkColorScheme else LightColorScheme
        ThemeMode.DARK -> DarkColorScheme
        ThemeMode.LIGHT -> LightColorScheme
        ThemeMode.CUSTOM -> customColors?.toColorScheme() ?: DarkColorScheme
    }
    MaterialTheme(
        colorScheme = colorScheme,
        content = content
    )
}
