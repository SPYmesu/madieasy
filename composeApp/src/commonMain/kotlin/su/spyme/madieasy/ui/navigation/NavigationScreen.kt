package su.spyme.madieasy.ui.navigation

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import io.ktor.http.decodeURLQueryComponent
import io.ktor.http.encodeURLParameter
import kotlinx.coroutines.flow.MutableStateFlow
import su.spyme.madieasy.BuildInfo
import su.spyme.madieasy.data.link.ShareLink
import su.spyme.madieasy.data.link.parseShareLink
import su.spyme.madieasy.analytics.TrackScreenView
import su.spyme.madieasy.data.model.ScheduleSubject
import su.spyme.madieasy.ui.strings.LocalStrings

/**
 * Навигатор: главный экран, маршрут или планы корпуса. Внутри — наш
 * `webapp/screens/navigation.js` через [MadiWebView]; шапку и кнопку
 * «назад» рисует сама страница, как в webapp. Переход на другой экран
 * навигатора или на расписание преподавателя (из карточки кафедры)
 * страница просит через [WebBridge] — он ложится в нативный стек,
 * поэтому работают системная «назад» и повторное нажатие на вкладку.
 *
 * @param group очная группа: по её расписанию страница предлагает маршрут до пары.
 * @param onBack null — корень вкладки, стрелки «назад» нет.
 */
@Composable
fun NavigationScreen(
    from: String?,
    to: String?,
    building: String?,
    group: ScheduleSubject.FullTimeGroup?,
    language: String,
    onBack: (() -> Unit)?,
    /** Нативный маршрут из [parseBridgeHash]. */
    onOpen: (Any) -> Unit,
) {
    val s = LocalStrings.current
    TrackScreenView("Navigation")
    val params = listOfNotNull(
        from?.takeIf { it.isNotBlank() }?.let { "from=" + it.encodeURLParameter() },
        to?.takeIf { it.isNotBlank() }?.let { "to=" + it.encodeURLParameter() },
        building?.takeIf { it.isNotBlank() }?.let { "building=" + it.encodeURLParameter() },
    )
    // from/to – квери самого хэш-роута (#/nav?from=…).
    val hash = if (params.isEmpty()) "#/nav" else "#/nav?" + params.joinToString("&")
    BridgeWebScreen(hash, group, language, s.navFloorLoadFailed, onBack, onOpen)
}

/**
 * Экран webapp без нативного двойника ([WebPageRoute]): та же страница с
 * мостиком, что у навигатора, – шапку и «назад» рисует она сама.
 */
@Composable
fun WebPageScreen(
    hash: String,
    group: ScheduleSubject.FullTimeGroup?,
    language: String,
    onBack: () -> Unit,
    onOpen: (Any) -> Unit,
) {
    TrackScreenView("WebPage")
    BridgeWebScreen(hash, group, language, LocalStrings.current.text("pageLoadFailed"), onBack, onOpen)
}

@Composable
private fun BridgeWebScreen(
    hash: String,
    group: ScheduleSubject.FullTimeGroup?,
    language: String,
    errorTitle: String,
    onBack: (() -> Unit)?,
    onOpen: (Any) -> Unit,
) {
    val palette = MaterialTheme.colorScheme.toUrlPalette()
    // Стрелка «назад» — по первому показу экрана. При смене вкладки App.kt
    // сразу меняет текущую вкладку, и уходящий навигатор на время анимации
    // получал стрелку: адрес менялся, и страница грузилась заново — и при
    // уходе, и при возврате.
    val hasBack = remember { onBack != null }
    val url = remember(hash, group, language, palette) {
        buildBridgeUrl(hash, group, language, palette, hasBack = hasBack)
    }
    val currentOnBack by rememberUpdatedState(onBack)
    val currentOnOpen by rememberUpdatedState(onOpen)
    val bridge = remember {
        WebBridge(
            onBack = { currentOnBack?.invoke() },
            onOpen = { target -> parseBridgeHash(target)?.let { currentOnOpen(it) } },
        )
    }
    var lastError by remember(url) { mutableStateOf<String?>(null) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .windowInsetsPadding(WindowInsets.statusBars)
            // Страница кончается над клавиатурой: поле у нижнего края остаётся на виду.
            .imePadding(),
    ) {
        MadiWebView(
            url = url,
            modifier = Modifier.fillMaxSize(),
            onError = { lastError = it },
            bridge = bridge,
        )
        lastError?.let { WebLoadError(errorTitle, it, url) }
    }
}

/** Цвета темы для страницы — в порядке COLOR_KEYS из webapp/js/theme.js. */
private fun ColorScheme.toUrlPalette(): String = listOf(
    primary, onPrimary, primaryContainer, onPrimaryContainer,
    secondary, onSecondary, secondaryContainer, onSecondaryContainer,
    tertiary, onTertiary, tertiaryContainer, onTertiaryContainer,
    error, onError, background, onBackground,
    surface, onSurface, surfaceVariant, onSurfaceVariant,
    outline, outlineVariant,
).joinToString("-") { (it.toArgb() and 0xFFFFFF).toString(16).padStart(6, '0') }

private fun buildBridgeUrl(
    hash: String,
    group: ScheduleSubject.FullTimeGroup?,
    language: String,
    palette: String,
    hasBack: Boolean,
): String = buildString {
    append(BuildInfo.NAV_WEBAPP_URL.trimEnd('/'))
    // native=1 – страница внутри приложения, shell=1 – шапку рисует она
    // сама, back=1 – у экрана есть куда вернуться. Это квери до «#».
    append("/?").append(webAppQuery()).append("&shell=1")
    if (hasBack) append("&back=1")
    append("&lang=").append(language)
    append("&palette=").append(palette)
    if (group != null) append("&group=${group.id}&name=${group.name.encodeURLParameter()}")
    append(hash)
}

private fun queryParams(query: String): Map<String, String> = query.split('&')
    .filter { '=' in it }
    .associate { it.substringBefore('=') to it.substringAfter('=').decodeURLQueryComponent(plusIsSpace = true) }

/** Экраны webapp (`registerScreens` в webapp/js/main.js), у которых есть нативный двойник без параметров. */
private val NATIVE_SCREENS: Map<String, Any> = mapOf(
    "/settings/appearance" to AppearanceRoute,
    "/settings/appearance/editor" to CustomThemeEditorRoute,
    "/settings/exams" to ExamScheduleRoute,
    "/settings/calendar" to CalendarRoute,
    "/settings/calendar/setup" to CalendarSetupRoute,
    "/settings/curriculum" to CurriculumRoute,
    "/settings/curriculum/setup" to CurriculumSetupRoute,
    "/settings/compare" to CompareScheduleRoute,
    "/settings/room" to RoomSearchRoute,
    "/settings/privacy" to PrivacyPolicyRoute,
    "/news" to NewsRoute,
    "/ratings" to RatingsRoute,
)

/**
 * Главная и выбор группы: остаёмся на месте. Выбор группы webapp открывает и сам
 * (`healPlaceholderGroup` в main.js), а не только по нажатию.
 */
private val ROOT_SCREENS = setOf("/", "/groups")

/**
 * Адрес из мостика → нативный экран: `#/nav?from=…&to=…` — навигатор,
 * `#/settings/teacher/<id>?name=…&ftName=…&exKey=…` (`teacherHref` в
 * webapp/js/subject.js, id «_» – очного нет) – расписание преподавателя,
 * экраны из [NATIVE_SCREENS] – их нативные двойники. Остальное – тот же
 * адрес в [WebPageRoute]; `#/schedule` и `#/settings` – корни вкладок (App.kt
 * переключает вкладку), [ROOT_SCREENS] и битые адреса – null.
 */
internal fun parseBridgeHash(hash: String): Any? {
    val path = hash.removePrefix("#").substringBefore('?').trimEnd('/').ifEmpty { "/" }
    val params = queryParams(hash.substringAfter('?', ""))
    if (path in ROOT_SCREENS) return null
    NATIVE_SCREENS[path]?.let { return it }
    when (path) {
        // Корни вкладок (ссылки базы знаний): App.kt переключает вкладку, а не кладёт второй корень в стек.
        "/schedule" -> return ScheduleRoute
        "/settings" -> return SettingsRoute
        "/nav" -> return NavigationRoute(from = params["from"], to = params["to"], building = params["building"])
        "/materials" -> return MaterialsRoute(params["kafedra"].orEmpty())
        "/settings/teacher-search" -> return TeacherSearchRoute(params["query"].orEmpty())
    }
    val teacherId = path.removePrefix("/settings/teacher/").takeIf { it != path }
    if (teacherId != null) {
        if ('/' in teacherId) return null
        val name = params["name"]?.takeIf { it.isNotBlank() } ?: return null
        return TeacherScheduleRoute(
            displayName = name,
            fullTimeId = teacherId.toIntOrNull() ?: -1,
            fullTimeName = params["ftName"].orEmpty(),
            extramuralKey = params["exKey"].orEmpty(),
        )
    }
    return WebPageRoute("#" + hash.removePrefix("#"))
}

/**
 * Одно открытие ссылки. Не data class: тот же адрес, открытый ещё раз, – новое значение,
 * иначе StateFlow его не заметил бы, и повторное нажатие пропало бы.
 */
class AppLink(val url: String) {
    // Экран, на котором начали обрабатывать ссылку: переживает поворот вместе с ней, иначе
    // новая композиция сочла бы исходным экран, куда человек уже ушёл, и открыла бы поверх.
    // Id записи стека NavController сохраняет при пересоздании.
    var startEntryId: String? = null
}

/** Ссылка, которой открыли приложение: кладёт платформа (MainActivity), забирает App.kt. */
object PendingAppLink {
    val url = MutableStateFlow<AppLink?>(null)
}

/** Хосты, ссылки которых открываются в приложении (App Links в AndroidManifest.xml). */
private val LINK_HOSTS = setOf("madieasy.ru")

/**
 * Ссылка на сайт → нативный экран. Ссылки «Поделиться» – `/link/<вид>/<токен>`
 * ([ShareLink]): маршрут и вопрос базы знаний открываются сразу, преподавателя
 * App.kt ищет по справочнику ([ShareLink.Teacher]). Старые ссылки с квери
 * главной (`/?from=…&to=…`, `/?teacher=<id>&name=…`, `/?kb=<id>`) уже напечатаны
 * в QR и разосланы – разбираем и их. Ссылка с хэш-роутом (`/#/nav?…`, скопированная
 * из адресной строки) разбирается как адрес мостика. Остальное – null: обычный старт.
 */
internal fun parseAppLink(url: String): Any? {
    val afterScheme = url.substringAfter("://", "")
    val host = afterScheme.substringBefore('/').substringBefore('?').substringBefore('#').lowercase()
    if (host !in LINK_HOSTS) return null
    // Путь – до `?` и `#`: иначе у адреса без пути `/link/…` вычитался бы из квери.
    val path = "/" + afterScheme.substringBefore('?').substringBefore('#').substringAfter('/', "")
    when (val link = parseShareLink(path)) {
        is ShareLink.Route -> return NavigationRoute(from = link.from.ifEmpty { null }, to = link.to.ifEmpty { null })
        is ShareLink.Kb -> return WebPageRoute("#/kb/${link.id}")
        is ShareLink.Teacher -> return link
        // Испорченная короткая ссылка – обычный старт, как редирект на главную у сервера,
        // а не разбор её квери старыми правилами.
        null -> if (path.startsWith("/link/")) return null
    }
    val hash = url.substringAfter('#', "")
    if (hash.isNotEmpty()) parseBridgeHash(hash)?.let { return it }
    val params = queryParams(url.substringBefore('#').substringAfter('?', ""))
    val from = params["from"]?.takeIf { it.isNotBlank() }
    val to = params["to"]?.takeIf { it.isNotBlank() }
    if (from != null || to != null) return NavigationRoute(from = from, to = to)
    params["kb"]?.takeIf { id -> id.isNotEmpty() && id.all { it.isDigit() } }?.let { return WebPageRoute("#/kb/$it") }
    val teacherId = params["teacher"] ?: return null
    val name = params["name"]?.takeIf { it.isNotBlank() } ?: return null
    return TeacherScheduleRoute(
        displayName = name,
        fullTimeId = teacherId.toIntOrNull() ?: -1,
        fullTimeName = params["ftName"].orEmpty(),
        extramuralKey = params["exKey"].orEmpty(),
    )
}
