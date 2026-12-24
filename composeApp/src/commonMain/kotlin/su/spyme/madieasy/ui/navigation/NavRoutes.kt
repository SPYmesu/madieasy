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

/** Расписание группы из сравнения, открытое на время: выбранную группу не меняет. */
@Serializable
data class GroupViewRoute(val id: Int, val name: String)

@Serializable
object RoomSearchRoute

@Serializable
object PrivacyPolicyRoute

@Serializable
object NewsRoute

@Serializable
object RatingsRoute

/** «Материалы кафедр»; [kafedra] — сразу документы одной кафедры. */
@Serializable
data class MaterialsRoute(val kafedra: String = "")

@Serializable
data class TeacherSearchRoute(val query: String = "")

@Serializable
data class TeacherScheduleRoute(
    val displayName: String,
    // -1 / "" означают «нет очного/заочного источника» (Route не несёт null).
    val fullTimeId: Int = -1,
    val fullTimeName: String = "",
    val extramuralKey: String = "",
)

@Serializable
data class NavigationRoute(
    val from: String? = null,
    val to: String? = null,
    val building: String? = null,
)

/**
 * Экран webapp, у которого нет нативного двойника: навигатор просит его
 * через мостик (`#/news/<slug>` и экраны, которых в приложении ещё нет).
 * Так новые кнопки навигатора работают без релиза.
 */
@Serializable
data class WebPageRoute(val hash: String)
