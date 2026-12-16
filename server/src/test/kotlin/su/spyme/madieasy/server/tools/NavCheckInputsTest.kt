package su.spyme.madieasy.server.tools

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class NavCheckInputsTest {
    @Test
    fun `missing data directory cannot pass a check`() {
        val directory = Files.createTempDirectory("nav-check").toFile()
        try {
            val error = assertFailsWith<IllegalArgumentException> {
                checkNavigationData(arrayOf(directory.resolve("missing").absolutePath))
            }
            assertTrue(error.message.orEmpty().contains("навигационных данных"))
        } finally {
            directory.delete()
        }
    }

    @Test
    fun `explicit missing svg directory cannot skip svg validation`() {
        val directory = Files.createTempDirectory("nav-check").toFile()
        try {
            val error = assertFailsWith<IllegalArgumentException> {
                checkNavigationData(arrayOf(directory.absolutePath, directory.resolve("missing").absolutePath))
            }
            assertTrue(error.message.orEmpty().contains("SVG-директории"))
        } finally {
            directory.delete()
        }
    }
}
