package su.spyme.madieasy.data.model

import kotlin.test.Test
import kotlin.test.assertEquals

class LessonPinTest {

    private val legacy = LessonPin(20000, 1, "09:55 - 11:25", "Физика")
    private val other = LessonPin(20000, 1, "09:55 - 11:25", "Химия", owner = "g:2")

    @Test
    fun `пин другой группы не виден`() {
        assertEquals(listOf(other), listOf(legacy, other).ownedBy("g:2"))
        assertEquals(emptyList(), listOf(legacy, other).ownedBy("g:1"))
    }

    @Test
    fun `старый пин без владельца достаётся текущей группе, чужой не трогается`() {
        val claimed = listOf(legacy, other).claimedBy("g:1")
        assertEquals(listOf("g:1", "g:2"), claimed.map { it.owner })
    }
}
