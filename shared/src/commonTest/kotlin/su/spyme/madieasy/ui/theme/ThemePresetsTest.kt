package su.spyme.madieasy.ui.theme

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ThemePresetsTest {

    @Test
    fun `контраст совпадает с известными значениями WCAG`() {
        val white = 0xFFFFFFFF
        val black = 0xFF000000
        assertEquals(21.0, contrast(black, white), 1e-9, "максимум шкалы")
        assertEquals(21.0, contrast(white, black), 1e-9, "порядок цветов не важен")
        assertEquals(1.0, contrast(white, white), 1e-9, "минимум шкалы")
        // #777777 на белом - классические 4.48:1, чуть не дотягивающие до AA; #767676 - 4.54:1, уже проходит.
        assertEquals(4.48, contrast(0xFF777777, white), 0.01)
        assertEquals(4.54, contrast(0xFF767676, white), 0.01)
    }

    @Test
    fun `у каждой готовой темы читаемый текст`() {
        val problems = ThemePresets.all.flatMap { p ->
            val c = p.colors
            listOf(
                // Обычный текст — WCAG AA 4.5:1, текст на кнопках/акцентах — 3:1.
                Triple("onBackground/background", contrast(c.onBackground, c.background), 4.5),
                Triple("onSurface/surface", contrast(c.onSurface, c.surface), 4.5),
                Triple("onSurfaceVariant/surface", contrast(c.onSurfaceVariant, c.surface), 4.5),
                Triple("onSurface/surfaceVariant", contrast(c.onSurface, c.surfaceVariant), 4.5),
                Triple("primary/surface", contrast(c.primary, c.surface), 3.0),
                Triple("onPrimary/primary", contrast(c.onPrimary, c.primary), 3.0),
                Triple("onSecondary/secondary", contrast(c.onSecondary, c.secondary), 3.0),
                Triple("onTertiary/tertiary", contrast(c.onTertiary, c.tertiary), 3.0),
                Triple("onPrimaryContainer", contrast(c.onPrimaryContainer, c.primaryContainer), 4.5),
                Triple("onSecondaryContainer", contrast(c.onSecondaryContainer, c.secondaryContainer), 4.5),
                Triple("onTertiaryContainer", contrast(c.onTertiaryContainer, c.tertiaryContainer), 4.5),
                Triple("onError/error", contrast(c.onError, c.error), 3.0),
            ).filter { it.second < it.third }
                .map { "${p.id} ${it.first}: ${(it.second * 100).toInt() / 100.0} < ${it.third}" }
        }
        assertTrue(problems.isEmpty(), problems.joinToString("\n"))
    }

    @Test
    fun `id уникальны, у каждой темы кроме AMOLED четыре вариации, тёмные распознаются по фону`() {
        val all = ThemePresets.all
        assertEquals(all.size, all.map { it.id }.toSet().size)
        for (f in ThemePresets.families - "amoled") {
            assertEquals(ThemePresets.variants, ThemePresets.ofFamily(f).map { it.variant })
        }
        val wrong = all.filter { it.colors.isDark() != (it.variant?.endsWith("dark") ?: true) }.map { it.id }
        assertTrue(wrong.isEmpty(), "тёмная/светлая не совпала с фоном: $wrong")
    }
}
