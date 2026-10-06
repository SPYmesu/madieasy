package su.spyme.madieasy.ui.theme

import su.spyme.madieasy.data.model.CustomThemeColors
import su.spyme.madieasy.ui.strings.Strings
import kotlin.math.pow

/**
 * Готовые темы оформления. Выбор пресета = записать его палитру в
 * `customColors` и включить `ThemeMode.CUSTOM`, дальше её можно
 * подкрутить в редакторе. Webapp получает тот же список через
 * theme.json (`presets`), см. GenerateWebappAssets.
 *
 * Тема ([family]) — набор оттенков; у всех, кроме AMOLED, есть четыре
 * вариации ([variant]): нежная/неоновая × тёмная/светлая.
 */
data class ThemePreset(val id: String, val family: String, val variant: String?, val colors: CustomThemeColors)

object ThemePresets {

    val variants = listOf("soft-dark", "soft-light", "neon-dark", "neon-light")

    /** Оттенки (HSL hue) основного, вторичного и третичного цвета темы. */
    private val hues = listOf(
        "fire" to Triple(6.0, 30.0, 48.0),
        "ocean" to Triple(192.0, 165.0, 35.0),
        "forest" to Triple(125.0, 85.0, 45.0),
        "sunset" to Triple(22.0, 345.0, 45.0),
        "lavender" to Triple(255.0, 225.0, 320.0),
        "lilac" to Triple(290.0, 320.0, 200.0),
    )

    val all: List<ThemePreset> =
        listOf(preset("amoled", "amoled", null, dark = true, 0xFF000000, 0xFF121212, 0xFF5B9BD5, 0xFF4CAF50, 0xFFFF9800)) +
            hues.flatMap { (family, h) -> variants.map { variant(family, it, h) } }

    /** id тем в порядке показа: amoled, ocean, forest, … */
    val families: List<String> = all.map { it.family }.distinct()

    fun ofFamily(family: String): List<ThemePreset> = all.filter { it.family == family }

    /** Название темы или вариации: ключи — id тем и id вариаций. */
    fun name(s: Strings, id: String): String = s.themePresetNames[id] ?: id

    private fun variant(family: String, variant: String, h: Triple<Double, Double, Double>): ThemePreset {
        val dark = variant.endsWith("dark")
        val (background, surface) = when (variant) {
            "soft-dark" -> hsl(h.first, 0.20, 0.10) to hsl(h.first, 0.18, 0.145)
            "soft-light" -> hsl(h.first, 0.40, 0.95) to hsl(h.first, 0.50, 0.985)
            "neon-dark" -> hsl(h.first, 0.50, 0.045) to hsl(h.first, 0.40, 0.09)
            else -> hsl(h.first, 0.55, 0.94) to WHITE
        }
        val (sat, light) = when (variant) {
            "soft-dark" -> 0.45 to 0.74
            "soft-light" -> 0.38 to 0.42
            "neon-dark" -> 1.0 to 0.58
            else -> 1.0 to 0.36
        }
        // Неоновые жёлтые/зелёные на белом и тёмные фиолетовые на чёрном
        // не добирают контраста — дотягиваем яркость, пока не прочитается.
        // Неоновые светлые держим на 4.5:1 — яркий цвет на белом иначе «звенит».
        val minContrast = if (variant == "neon-light") 4.5 else 3.2
        fun accent(hue: Double): Long {
            var c = hsl(hue, sat, light)
            while (contrast(c, surface) < minContrast) c = mix(c, if (dark) WHITE else BLACK, 0.08)
            return c
        }
        return preset("$family-$variant", family, variant, dark, background, surface, accent(h.first), accent(h.second), accent(h.third))
    }

    /**
     * Палитра из пяти базовых цветов: контейнеры, текст и обводки
     * досчитываются смешиванием, чтобы не выписывать 22 цвета на тему.
     */
    private fun preset(
        id: String, family: String, variant: String?, dark: Boolean,
        background: Long, surface: Long, primary: Long, secondary: Long, tertiary: Long,
    ): ThemePreset {
        val ink = if (dark) mix(WHITE, primary, 0.04) else mix(BLACK, primary, 0.08)
        fun container(c: Long) = if (dark) mix(c, background, 0.62) else mix(c, WHITE, 0.74)
        fun onContainer(c: Long) = if (dark) mix(c, WHITE, 0.78) else mix(c, BLACK, 0.7)
        val error = if (dark) 0xFFE57373 else 0xFFD32F2F
        return ThemePreset(id, family, variant, CustomThemeColors(
            primary = primary, onPrimary = onColor(primary),
            primaryContainer = container(primary), onPrimaryContainer = onContainer(primary),
            secondary = secondary, onSecondary = onColor(secondary),
            secondaryContainer = container(secondary), onSecondaryContainer = onContainer(secondary),
            tertiary = tertiary, onTertiary = onColor(tertiary),
            tertiaryContainer = container(tertiary), onTertiaryContainer = onContainer(tertiary),
            error = error, onError = onColor(error),
            background = background, onBackground = ink,
            surface = surface, onSurface = ink,
            surfaceVariant = mix(surface, ink, if (dark) 0.11 else 0.08),
            onSurfaceVariant = mix(ink, surface, 0.2),
            outline = mix(surface, ink, 0.35),
            outlineVariant = mix(surface, ink, 0.2),
        ))
    }
}

private const val WHITE = 0xFFFFFFFF
private const val BLACK = 0xFF000000

/** a → b на долю [t] по каждому каналу, альфа всегда непрозрачная. */
internal fun mix(a: Long, b: Long, t: Double): Long {
    fun ch(c: Long, shift: Int) = (c shr shift) and 0xFF
    fun lerp(shift: Int) = (ch(a, shift) + (ch(b, shift) - ch(a, shift)) * t).toLong()
    return 0xFF000000 or (lerp(16) shl 16) or (lerp(8) shl 8) or lerp(0)
}

/** HSL → ARGB; [h] в градусах, [s] и [l] — 0..1. */
internal fun hsl(h: Double, s: Double, l: Double): Long {
    val c = (1 - kotlin.math.abs(2 * l - 1)) * s
    val hp = ((h % 360 + 360) % 360) / 60
    val x = c * (1 - kotlin.math.abs(hp % 2 - 1))
    val (r, g, b) = when (hp.toInt()) {
        0 -> Triple(c, x, 0.0); 1 -> Triple(x, c, 0.0); 2 -> Triple(0.0, c, x)
        3 -> Triple(0.0, x, c); 4 -> Triple(x, 0.0, c); else -> Triple(c, 0.0, x)
    }
    val m = l - c / 2
    fun ch(v: Double) = ((v + m) * 255).toLong().coerceIn(0, 255)
    return 0xFF000000 or (ch(r) shl 16) or (ch(g) shl 8) or ch(b)
}

/** Относительная яркость по WCAG. */
internal fun luminance(c: Long): Double {
    fun lin(shift: Int): Double {
        val v = ((c shr shift) and 0xFF) / 255.0
        return if (v <= 0.03928) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4)
    }
    return 0.2126 * lin(16) + 0.7152 * lin(8) + 0.0722 * lin(0)
}

internal fun contrast(a: Long, b: Long): Double {
    val (hi, lo) = luminance(a).let { la -> luminance(b).let { lb -> maxOf(la, lb) to minOf(la, lb) } }
    return (hi + 0.05) / (lo + 0.05)
}

/** Белый или почти чёрный текст — что контрастнее на [c]. */
private fun onColor(c: Long): Long = if (contrast(c, WHITE) >= contrast(c, 0xFF1A1A1A)) WHITE else 0xFF1A1A1A

/** Тёмная ли палитра — по яркости фона; нужно, чтобы собрать тёмную или светлую Material-схему. */
fun CustomThemeColors.isDark(): Boolean = luminance(background) < 0.5
