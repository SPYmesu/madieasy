package su.spyme.madieasy.data.repository

import su.spyme.madieasy.data.model.AcademicTerm
import su.spyme.madieasy.data.model.ExamScheduleState
import su.spyme.madieasy.data.model.Teacher
import su.spyme.madieasy.data.model.TeacherSchedule
import su.spyme.madieasy.data.network.MadiApi
import su.spyme.madieasy.data.parser.ExamScheduleParser
import su.spyme.madieasy.data.parser.TeacherScheduleParser

class TeacherRepository(private val api: MadiApi) {

    private var cachedTeachers: List<Teacher>? = null
    private var cachedTerm: AcademicTerm? = null

    suspend fun getTeachers(): List<Teacher> {
        cachedTeachers?.let { return it }
        val html = api.getTeacherListHtml()
        val list = TeacherScheduleParser.parseTeacherList(html)
        cachedTerm = TeacherScheduleParser.parseCurrentTerm(html)
        cachedTeachers = list
        return list
    }

    fun findByName(name: String): Teacher? {
        val trimmed = name.trim().replace(Regex("\\s+"), " ")
        return cachedTeachers?.firstOrNull { it.name == trimmed }
    }

    // Год и семестр приезжают вместе со списком преподавателей — если
    // расписание запросили раньше списка (избранный преподаватель на
    // старте), список подгружаем сами.
    private suspend fun currentTerm(): AcademicTerm {
        cachedTerm?.let { return it }
        getTeachers()
        return checkNotNull(cachedTerm)
    }

    suspend fun getSchedule(prId: Int, prName: String): TeacherSchedule? {
        val term = currentTerm()
        val html = api.getTeacherScheduleHtml(prId, prName, term.yearId, term.semNo)
        return TeacherScheduleParser.parseSchedule(html)
    }

    suspend fun getExamSchedule(prId: Int, prName: String): ExamScheduleState {
        val term = currentTerm()
        val html = api.getTeacherExamScheduleHtml(prId, prName, term.yearId, term.semNo)
        return ExamScheduleParser.parse(html, teacherLayout = true)
    }
}
