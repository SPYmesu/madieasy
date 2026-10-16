package su.spyme.madieasy.data.repository

import su.spyme.madieasy.data.model.AcademicTerm
import su.spyme.madieasy.data.model.ExamScheduleState
import su.spyme.madieasy.data.model.Teacher
import su.spyme.madieasy.data.model.TeacherSchedule
import su.spyme.madieasy.data.network.MadiApi
import su.spyme.madieasy.data.network.ReserveApi
import su.spyme.madieasy.data.network.madiOrReserve
import su.spyme.madieasy.data.parser.ExamScheduleParser
import su.spyme.madieasy.data.parser.TeacherScheduleParser

class TeacherRepository(private val api: MadiApi, private val reserve: ReserveApi? = null) {

    private var cachedTeachers: List<Teacher>? = null
    private var cachedTerm: AcademicTerm? = null

    suspend fun getTeachers(): List<Teacher> {
        cachedTeachers?.let { return it }
        // С резерва год и семестр не приходят: сервер подставляет их сам.
        val list = reserve.madiOrReserve({ teachers() }) { loadFromMadi() }
        cachedTeachers = list
        return list
    }

    private suspend fun loadFromMadi(): List<Teacher> {
        val html = api.getTeacherListHtml()
        cachedTerm = TeacherScheduleParser.parseCurrentTerm(html)
        return TeacherScheduleParser.parseTeacherList(html)
    }

    // Год и семестр приезжают вместе со списком преподавателей — если
    // расписание запросили раньше списка (избранный преподаватель на
    // старте) или список пришёл с резерва, читаем его у МАДИ сами.
    private suspend fun currentTerm(): AcademicTerm {
        cachedTerm?.let { return it }
        loadFromMadi()
        return checkNotNull(cachedTerm)
    }

    suspend fun getSchedule(prId: Int, prName: String): TeacherSchedule? =
        reserve.madiOrReserve({ teacherSchedule(prId, prName) }) {
            val term = currentTerm()
            TeacherScheduleParser.parseSchedule(api.getTeacherScheduleHtml(prId, prName, term.yearId, term.semNo))
        }

    suspend fun getExamSchedule(prId: Int, prName: String): ExamScheduleState =
        reserve.madiOrReserve({ teacherExams(prId, prName) }) {
            val term = currentTerm()
            ExamScheduleParser.parse(
                api.getTeacherExamScheduleHtml(prId, prName, term.yearId, term.semNo),
                teacherLayout = true,
            )
        }
}
