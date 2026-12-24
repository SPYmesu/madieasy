package su.spyme.madieasy.server.materials

import kotlinx.datetime.LocalDate
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MaterialsServiceTest {

    private val dir: File = createTempDirectory("materials").toFile().apply {
        resolve("index.json").writeText(
            """[
              {"id":"lab3p","title":"3П Определение удельного сопротивления проволоки","kafedra":"Физика",
               "section":"Лабораторные работы","ext":"pdf","size":1000,"date":"2026-09-17","source":"https://madi.ru/3p.pdf",
               "text":"цель работы измерить сопротивление"},
              {"id":"quest","title":"Вопросы к экзамену 1бСТРн1-11","kafedra":"Физика",
               "section":"Вопросы к зачетам","ext":"docx","size":20,"date":"2026-04-23","source":"https://madi.ru/q.docx",
               "text":"закон ома удельное сопротивление проводника"},
              {"id":"smeta","title":"Пуркин А.В. Определение сметной стоимости работ по строительству",
               "kafedra":"Экономика дорожного хозяйства","section":"Учебно-методическая литература",
               "ext":"pdf","size":700,"source":"https://lib.madi.ru/fel15M270.pdf","text":""}
            ]""",
        )
        resolve("subjects.json").writeText("""{"физика":["Физика"],"иностранныйязык":["Иностранные языки"]}""")
        resolve("retakes.json").writeText(
            """[
              {"kafedra":"Гидравлика","discipline":"Гидравлика","teacher":"Виноградов Б.А.","groups":["3бЗС","3бДВС1"],
               "dates":["2026-09-15","2026-12-22"],"time":"13:10 – 13:50","room":"38","source":"Первая повторная"},
              {"kafedra":"Физика","discipline":"Физика","teacher":"","groups":["1бСТРн1"],
               "dates":["2026-09-20"],"time":"","room":"","source":"Первая повторная"}
            ]""",
        )
        resolve("files").mkdir()
        resolve("files/lab3p.pdf").writeText("%PDF")
    }

    private val service = MaterialsService(dir)

    @Test
    fun `все слова запроса обязательны, совпадение в названии выше текста`() {
        assertEquals(listOf("lab3p", "quest"), service.search("удельного сопротивления").map { it.id })
        assertEquals(listOf("smeta"), service.search("пуркин смет").map { it.id })
        assertTrue(service.search("пуркин физика").isEmpty())
    }

    @Test
    fun `кафедра без запроса отдаёт все её документы, без кафедры — ничего`() {
        assertEquals(setOf("lab3p", "quest"), service.search("", "Физика").map { it.id }.toSet())
        assertTrue(service.search("").isEmpty())
        assertEquals(listOf(KafedraCount("Физика", 2), KafedraCount("Экономика дорожного хозяйства", 1)), service.kafedras())
    }

    @Test
    fun `предмет из расписания находит кафедру только с материалами`() {
        assertEquals(listOf(KafedraCount("Физика", 2)), service.kafedrasOf("Физика"))
        assertTrue(service.kafedrasOf("Иностранный язык").isEmpty(), "у кафедры нет документов в каталоге")
    }

    @Test
    fun `пересдачи — только будущие даты, по группе и преподавателю`() {
        val today = LocalDate(2026, 10, 24)
        val byGroup = service.retakes("3бдвс1", null, today)
        assertEquals(listOf(listOf("2026-12-22")), byGroup.map { it.dates })
        assertEquals(byGroup, service.retakes(null, "Виноградов Б. А.", today))
        assertTrue(service.retakes("1бСТРн1", null, today).isEmpty(), "прошедшая пересдача не показывается")
        assertTrue(service.retakes(null, null, today).isEmpty())
    }

    @Test
    fun `список кафедры без запроса не обрезается`() {
        val docs = (1..300).joinToString(",", "[", "]") {
            """{"id":"d$it","title":"Документ $it","kafedra":"Физика","section":"","ext":"pdf","size":1,"source":"https://madi.ru/$it.pdf"}"""
        }
        val big = createTempDirectory("materials-big").toFile().apply { resolve("index.json").writeText(docs) }
        assertEquals(300, MaterialsService(big).search("", "Физика").size)
    }

    @Test
    fun `пересдачи перечитываются при смене файла, битый файл – ошибка, нет файла – пусто`() {
        val today = LocalDate(2026, 10, 24)
        val d = createTempDirectory("materials-retakes").toFile().apply { resolve("index.json").writeText("[]") }
        val file = d.resolve("retakes.json")
        val s = MaterialsService(d)
        assertTrue(s.retakes("3бдвс1", null, today).isEmpty(), "файла нет – данных нет")

        file.writeText("[]")
        file.setLastModified(1_000_000)
        assertTrue(s.retakes("3бдвс1", null, today).isEmpty(), "пустой валидный файл")

        file.writeText("не json")
        file.setLastModified(2_000_000)
        assertFailsWith<RetakesUnavailableException> { s.retakes("3бдвс1", null, today) }
        assertFailsWith<RetakesUnavailableException> { s.retakes("3бдвс1", null, today) }

        file.writeText(dir.resolve("retakes.json").readText())
        file.setLastModified(3_000_000)
        assertEquals(1, s.retakes("3бдвс1", null, today).size)
    }

    @Test
    fun `файл отдаётся по id, пропавший с диска — нет`() {
        assertEquals("lab3p", service.document("lab3p")?.first?.id)
        assertEquals(null, service.document("quest"))
        assertFalse(MaterialsService(null).available)
    }
}
