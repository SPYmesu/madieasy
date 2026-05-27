package su.spyme.madieasy.data.parser

import com.fleeksoft.ksoup.Ksoup
import com.fleeksoft.ksoup.nodes.Document
import com.fleeksoft.ksoup.nodes.Element
import su.spyme.madieasy.data.model.*

object CurriculumParser {

    fun parseSelectors(html: String): CurriculumSelectors {
        val doc = Ksoup.parse(html)

        val years = doc.select("select#year_sel option").mapNotNull { opt ->
            val id = opt.attr("value").toIntOrNull() ?: return@mapNotNull null
            val display = opt.text().trim().ifEmpty { return@mapNotNull null }
            AcademicYearOption(id, display)
        }
        val forms = doc.select("select#forma_sel option").mapNotNull { opt ->
            val id = opt.attr("value").toIntOrNull() ?: return@mapNotNull null
            StudyForm.fromId(id)
        }
        val specialties = doc.select("select#spec_sel option").mapNotNull { opt ->
            val id = opt.attr("value").toIntOrNull() ?: return@mapNotNull null
            if (id <= 0) return@mapNotNull null
            val display = opt.text().trim().ifEmpty { return@mapNotNull null }
            SpecialtyOption(id, display)
        }
        val courses = doc.select("select#kurs_sel option").mapNotNull { opt ->
            val id = opt.attr("value").toIntOrNull() ?: return@mapNotNull null
            val display = opt.text().trim().ifEmpty { return@mapNotNull null }
            val courseMatch = Regex("""(\d+)\s*Курс""").find(display) ?: return@mapNotNull null
            val course = courseMatch.groupValues[1].toIntOrNull() ?: return@mapNotNull null
            val isAutumn = display.contains("Осенний", ignoreCase = true)
            CourseSemesterOption(id, display, course, isAutumn)
        }

        return CurriculumSelectors(years, forms, specialties, courses)
    }

    fun parseCurriculum(html: String): Curriculum? {
        val text = html.trim()
        if (text.isEmpty()) return null
        if (text.contains("информация не найдена", ignoreCase = true)) return null

        val doc = Ksoup.parse(html)
        val meta = parseMeta(doc) ?: return null
        val disciplines = parseDisciplines(doc)
        if (disciplines.isEmpty()) return null

        return Curriculum(meta = meta, disciplines = disciplines)
    }

    private fun parseMeta(doc: Document): CurriculumMeta? {
        val table = doc.selectFirst("table.selectors") ?: return null
        var standard = ""
        var level = ""
        var year = ""
        var form = ""
        var crsSem = ""
        var weeks = 0

        for (row in table.select("tr")) {
            val th = row.selectFirst("th")?.text()?.trim().orEmpty()
            val td = row.selectFirst("td")?.text()?.trim().orEmpty()
            if (th.isEmpty()) continue
            when {
                th.contains("Стандарт", ignoreCase = true) -> standard = td
                th.contains("Уровень", ignoreCase = true) -> level = td
                th.contains("Учебный год", ignoreCase = true) -> year = td
                th.contains("Форма", ignoreCase = true) -> form = td
                th.contains("Курс", ignoreCase = true) && th.contains("Семестр", ignoreCase = true) -> crsSem = td
                th.contains("недель", ignoreCase = true) -> weeks = td.toIntOrNull() ?: 0
            }
        }
        return CurriculumMeta(
            standard = standard,
            level = level,
            year = year,
            form = form,
            courseSemester = crsSem,
            weeksInSemester = weeks
        )
    }

    private fun parseDisciplines(doc: Document): List<CurriculumDiscipline> {
        val table = doc.selectFirst("table.timetable") ?: return emptyList()
        val result = mutableListOf<CurriculumDiscipline>()
        for (row in table.select("tr")) {
            // Заголовок таблицы на <th> — пропускаем.
            if (row.select("th").isNotEmpty()) continue
            val cells = row.select("td")
            // Подзаголовок с названиями колонок (выделен <b>) — тоже.
            if (cells.isNotEmpty() && cells[0].select("b").isNotEmpty()) continue
            if (cells.size < 11) continue

            val name = cells[0].text().trim()
            if (name.isEmpty()) continue

            val discipline = CurriculumDiscipline(
                name = name,
                lectureHours = cells[1].text().trim().toIntOrNull() ?: 0,
                practiceHours = cells[2].text().trim().toIntOrNull() ?: 0,
                labHours = cells[3].text().trim().toIntOrNull() ?: 0,
                hasCourseWork = cells[4].hasMark(),
                hasCourseProject = cells[5].hasMark(),
                hasZachet = cells[6].hasMark(),
                hasExam = cells[7].hasMark(),
                practiceWeeks = cells[8].text().trim().toIntOrNull() ?: 0,
                rgrCount = cells[9].text().trim().toIntOrNull() ?: 0,
                referatCount = cells[10].text().trim().toIntOrNull() ?: 0
            )
            result.add(discipline)
        }
        return result
    }

    private fun Element.hasMark(): Boolean {
        val txt = text().trim()
        return txt.isNotEmpty() && txt != "0" && txt != "—" && txt != "-"
    }
}
