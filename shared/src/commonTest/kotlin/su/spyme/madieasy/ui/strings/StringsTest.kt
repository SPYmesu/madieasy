package su.spyme.madieasy.ui.strings

import su.spyme.madieasy.data.model.AppLanguage
import kotlin.test.Test
import kotlin.test.assertTrue

class StringsTest {

    private val placeholder = Regex("\\{[A-Za-z0-9_]+}")

    private fun tokens(s: String) = placeholder.findAll(s).map { it.value }.toSet()

    @Test
    fun `во всех языках одни и те же ключи словаря texts`() {
        val ru = stringsFor(AppLanguage.RU).texts
        val problems = AppLanguage.entries.filter { it != AppLanguage.RU }.flatMap { lang ->
            val other = stringsFor(lang).texts
            (ru.keys - other.keys).map { "$lang: нет ключа $it" } + (other.keys - ru.keys).map { "$lang: лишний ключ $it" }
        }
        assertTrue(problems.isEmpty(), problems.joinToString("\n"))
    }

    @Test
    fun `в переводах те же подстановки {…}, что и в русском тексте`() {
        val ru = stringsFor(AppLanguage.RU).texts
        val problems = AppLanguage.entries.filter { it != AppLanguage.RU }.flatMap { lang ->
            val other = stringsFor(lang).texts
            ru.mapNotNull { (key, text) ->
                val translated = other[key] ?: return@mapNotNull null
                if (tokens(text) == tokens(translated)) null
                else "$lang/$key: ${tokens(text)} != ${tokens(translated)}"
            }
        }
        assertTrue(problems.isEmpty(), problems.joinToString("\n"))
    }
}
