package su.spyme.madieasy.data.model

import kotlinx.serialization.Serializable

@Serializable
data class CurriculumDiscipline(
    val name: String,
    val lectureHours: Int,
    val practiceHours: Int,
    val labHours: Int,
    val hasCourseWork: Boolean,    // КР
    val hasCourseProject: Boolean, // КП
    val hasZachet: Boolean,        // ЗАЧ
    val hasExam: Boolean,          // ЭКЗ
    val practiceWeeks: Int,        // Недели
    val rgrCount: Int,             // РГР
    val referatCount: Int          // Реф
)

@Serializable
data class CurriculumMeta(
    val standard: String,
    val level: String,
    val year: String,
    val form: String,
    val courseSemester: String,
    val weeksInSemester: Int
)

@Serializable
data class Curriculum(
    val meta: CurriculumMeta,
    val disciplines: List<CurriculumDiscipline>
)

@Serializable
data class CourseSemesterOption(
    val id: Int,
    val displayName: String,
    val course: Int,
    val isAutumn: Boolean
)

@Serializable
data class CurriculumSelectors(
    val years: List<AcademicYearOption>,
    val forms: List<StudyForm>,
    val specialties: List<SpecialtyOption>,
    val courses: List<CourseSemesterOption>
)

@Serializable
data class CurriculumSelection(
    val levelId: Int,
    val yearId: Int,
    val formId: Int,
    val specialtyId: Int,
    val crsNo: Int,
    val crsSem: String
)

@Serializable
data class CachedCurriculum(
    val selection: CurriculumSelection,
    val curriculum: Curriculum,
    val cachedAt: Long
)
