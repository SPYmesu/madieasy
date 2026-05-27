package su.spyme.madieasy.data.repository

import su.spyme.madieasy.data.model.Exam
import su.spyme.madieasy.data.model.ExamScheduleState
import su.spyme.madieasy.data.model.Teacher
import su.spyme.madieasy.data.model.TeacherSchedule
import su.spyme.madieasy.data.network.MadiApi
import su.spyme.madieasy.data.parser.ExamScheduleParser
import su.spyme.madieasy.data.parser.TeacherScheduleParser

class TeacherRepository(private val api: MadiApi) {

    private var cachedTeachers: List<Teacher>? = null

    suspend fun getTeachers(): List<Teacher> {
        cachedTeachers?.let { return it }
        val html = api.getTeacherListHtml()
        val list = TeacherScheduleParser.parseTeacherList(html)
        cachedTeachers = list
        return list
    }

    fun findByName(name: String): Teacher? {
        val trimmed = name.trim().replace(Regex("\\s+"), " ")
        return cachedTeachers?.firstOrNull { it.name == trimmed }
    }

    suspend fun getSchedule(prId: Int, prName: String, yearId: Int = 25, semNo: Int = 2): TeacherSchedule? {
        val html = api.getTeacherScheduleHtml(prId, prName, yearId, semNo)
        return TeacherScheduleParser.parseSchedule(html)
    }

    suspend fun getExamSchedule(prId: Int, prName: String, yearId: Int = 25, semNo: Int = 2): ExamScheduleState {
        val html = api.getTeacherExamScheduleHtml(prId, prName, yearId, semNo)
        return ExamScheduleParser.parse(html)
    }
}
