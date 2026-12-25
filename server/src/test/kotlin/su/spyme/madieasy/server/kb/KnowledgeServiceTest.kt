package su.spyme.madieasy.server.kb

import su.spyme.madieasy.server.assistant.Embedder
import su.spyme.madieasy.server.assistant.dot
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class KnowledgeServiceTest {

    private val dir: File = createTempDirectory("kb").toFile().apply {
        resolve("kb.jsonl").writeText(
            """
            {"post_id": 1, "date": "2026-09-01", "category": "общежитие", "question": "Как заселиться в общежитие на первом курсе?", "answer": "Нужно подать заявление в деканат и пройти медосмотр.", "answer_sources": [1]}
            {"post_id": 2, "date": "2026-10-01", "category": "учёба и сессия", "question": "Что будет, если пропустить экзамен по болезни?", "answer": "Со справкой экзамен переносят, без неё ставят неявку.", "answer_sources": [2]}
            {"post_id": 3, "date": "2026-11-01", "category": "военная кафедра", "question": "Как поступить на военную кафедру?", "answer": "Отбор по физподготовке и оценкам за последний семестр."}
            {"post_id": 4, "date": "2026-08-01", "category": "учёба и сессия", "question": "Сколько раз можно пересдавать экзамен?", "answer": "Две пересдачи, потом комиссия. Даты – в [расписании сессии](#/settings/exams)."}
            {"post_id": "битая строка не выключает базу"}
            {"post_id": 5, "date": "2026-08-01", "categ

            """.trimIndent(),
        )
    }

    private val service = KnowledgeService(dir)

    @Test
    fun `ищет своими словами, а не все слова запроса`() {
        assertEquals(2, service.search("заболел и пропустил экзамен что делать").first().id)
        // «пересдать» и «пересдавать» – одна основа, лишние слова запроса не мешают.
        assertEquals(4, service.search("сколько раз дают пересдать экзамен у нас в мади").first().id)
    }

    @Test
    fun `понимает студенческие сокращения`() {
        assertEquals(listOf(1), service.search("общага").map { it.id })
        assertEquals(3, service.search("как попасть на военку").first().id)
    }

    @Test
    fun `пустой запрос – категория целиком или свежие`() {
        assertEquals(listOf(2, 4), service.search("", "учёба и сессия").map { it.id })
        assertEquals(listOf(3, 2, 1), service.search("", limit = 3).map { it.id })
        assertTrue(service.search("квантовая хромодинамика").isEmpty())
    }

    @Test
    fun `прямая ссылка и похожие без самого вопроса`() {
        assertEquals("Как поступить на военную кафедру?", service.entry(3)?.question)
        assertNull(service.entry(99))
        assertFalse(service.search("пересдать экзамен", exclude = 4).any { it.id == 4 })
    }

    @Test
    fun `без файла выключена`() {
        assertFalse(KnowledgeService(null).available)
        assertFalse(KnowledgeService(createTempDirectory("empty").toFile()).available)
    }

    @Test
    fun `адрес ссылки в ответе не находится поиском`() {
        assertTrue(service.search("settings exams").isEmpty())
        assertEquals(4, service.search("расписание сессии").first().id)
    }

    /** Смысл как набор тем: близость – доля общих. */
    private object Topics : Embedder {
        private val topics = listOf(setOf("общежит", "жить"), setOf("болезни", "температур"), setOf("военную", "офицер"), setOf("пересда"))
        override fun query(text: String): FloatArray {
            val v = FloatArray(topics.size) { i -> if (topics[i].any { it in text.lowercase() }) 1f else 0f }
            val norm = kotlin.math.sqrt(v dot v)
            return if (norm == 0f) v else FloatArray(v.size) { v[it] / norm }
        }
        override fun document(text: String) = query(text)
    }

    @Test
    fun `со смыслом находит запись без общих слов, а поиск по словам остаётся`() {
        val before = service.search("где жить")
        val smart = KnowledgeService(dir).apply { index(Topics) }
        assertTrue(before.isEmpty())
        assertEquals(listOf(1), smart.search("где жить").map { it.id })
        assertEquals(3, smart.search("стану ли офицером").first().id)
        // Темы запроса модель не знает – остаётся совпадение по словам.
        assertEquals(1, smart.search("медосмотр").first().id)
        assertTrue(smart.search("квантовая хромодинамика").isEmpty())
        assertFalse(smart.search("где жить", exclude = 1).any { it.id == 1 })
    }
}
