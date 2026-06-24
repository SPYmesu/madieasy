package su.spyme.madieasy.ui.navigation

import kotlinx.serialization.Serializable

@Serializable
object GroupSelectionRoute

@Serializable
object ScheduleRoute

@Serializable
object SettingsRoute

@Serializable
object CalendarRoute

@Serializable
object CalendarSetupRoute

@Serializable
object ExamScheduleRoute

@Serializable
object CurriculumRoute

@Serializable
object CurriculumSetupRoute

@Serializable
object AppearanceRoute

@Serializable
object CustomThemeEditorRoute

@Serializable
object CompareScheduleRoute

@Serializable
object RoomSearchRoute

@Serializable
object PrivacyPolicyRoute

@Serializable
object ZaochRoute

@Serializable
object NewsRoute

@Serializable
data class TeacherSearchRoute(val query: String = "")

@Serializable
data class TeacherScheduleRoute(val prId: Int, val prName: String)

@Serializable
data class NavigationRoute(
    val from: String? = null,
    val to: String? = null,
)
