package su.spyme.madieasy.ui.theme

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ThemeShareTest {

    @Test
    fun `тема переживает копирование и вставку`() {
        for (p in ThemePresets.all) {
            val text = ThemeShare.encode(p.colors, "0.7.18")
            assertTrue("\"appVersion\":\"0.7.18\"" in text)
            assertEquals(p.colors, ThemeShare.decode(text), p.id)
        }
    }

    @Test
    fun `текст вокруг JSON не мешает, недостающие цвета берутся из тёмной темы`() {
        val decoded = ThemeShare.decode("Моя тема: {\"colors\":{\"primary\":\"#FF0000\",\"unknown\":\"#00ff00\"}} пользуйтесь")
        assertEquals(DefaultThemeColors.Dark.copy(primary = 0xFFFF0000), decoded)
    }

    @Test
    fun `цветом считается только JSON-строка, число из шести цифр — нет`() {
        assertNull(ThemeShare.decode("{\"colors\":{\"primary\":255000}}"))
        val decoded = ThemeShare.decode("{\"colors\":{\"primary\":255000,\"secondary\":\"#00ff00\"}}")
        assertEquals(DefaultThemeColors.Dark.copy(secondary = 0xFF00FF00), decoded)
    }

    @Test
    fun `не тема — null`() {
        assertNull(ThemeShare.decode(""))
        assertNull(ThemeShare.decode("привет"))
        assertNull(ThemeShare.decode("{не json}"))
        assertNull(ThemeShare.decode("{\"colors\":{}}"))
        assertNull(ThemeShare.decode("{\"colors\":{\"primary\":\"красный\",\"surface\":\"#-12345\"}}"))
    }
}
