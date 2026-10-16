package su.spyme.madieasy.ui.navigation

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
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
import su.spyme.madieasy.BuildInfo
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
    /** [NavigationRoute] или [TeacherScheduleRoute]. */
    onOpen: (Any) -> Unit,
) {
    val s = LocalStrings.current
    TrackScreenView("Navigation")

    val palette = MaterialTheme.colorScheme.toUrlPalette()
    // Стрелка «назад» — по первому показу экрана. При смене вкладки App.kt
    // сразу меняет текущую вкладку, и уходящий навигатор на время анимации
    // получал стрелку: адрес менялся, и страница грузилась заново — и при
    // уходе, и при возврате.
    val hasBack = remember { onBack != null }
    val url = remember(from, to, building, group, language, palette) {
        buildNavUrl(from, to, building, group, language, palette, hasBack = hasBack)
    }
    val currentOnBack by rememberUpdatedState(onBack)
    val currentOnOpen by rememberUpdatedState(onOpen)
    val bridge = remember {
        WebBridge(
            onBack = { currentOnBack?.invoke() },
            onOpen = { hash -> parseBridgeHash(hash)?.let { currentOnOpen(it) } },
        )
    }
    var lastError by remember(url) { mutableStateOf<String?>(null) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .windowInsetsPadding(WindowInsets.statusBars),
    ) {
        MadiWebView(
            url = url,
            modifier = Modifier.fillMaxSize(),
            onError = { lastError = it },
            bridge = bridge,
        )
        lastError?.let { WebLoadError(s.navFloorLoadFailed, it, url) }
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

private fun buildNavUrl(
    from: String?,
    to: String?,
    building: String?,
    group: ScheduleSubject.FullTimeGroup?,
    language: String,
    palette: String,
    hasBack: Boolean,
): String {
    val params = listOfNotNull(
        from?.takeIf { it.isNotBlank() }?.let { "from=" + it.encodeURLParameter() },
        to?.takeIf { it.isNotBlank() }?.let { "to=" + it.encodeURLParameter() },
        building?.takeIf { it.isNotBlank() }?.let { "building=" + it.encodeURLParameter() },
    )
    return buildString {
        append(BuildInfo.NAV_WEBAPP_URL.trimEnd('/'))
        // native=1 — страница внутри приложения, shell=1 — шапку рисует она
        // сама, back=1 — у экрана есть куда вернуться. Это квери до «#»;
        // from/to — уже квери самого хэш-роута (#/nav?from=…).
        append("/?").append(webAppQuery()).append("&shell=1")
        if (hasBack) append("&back=1")
        append("&lang=").append(language)
        append("&palette=").append(palette)
        if (group != null) append("&group=${group.id}&name=${group.name.encodeURLParameter()}")
        append("#/nav")
        if (params.isNotEmpty()) append('?').append(params.joinToString("&"))
    }
}

/**
 * Адрес из мостика → нативный экран: `#/nav?from=…&to=…` — навигатор,
 * `#/settings/teacher/<id>?name=…&ftName=…&exKey=…` (`teacherHref` в
 * webapp/js/subject.js, id «_» — очного нет) — расписание преподавателя.
 * Чужие адреса — null.
 */
internal fun parseBridgeHash(hash: String): Any? {
    val path = hash.removePrefix("#").substringBefore('?')
    val params = hash.substringAfter('?', "").split('&')
        .filter { '=' in it }
        .associate { it.substringBefore('=') to it.substringAfter('=').decodeURLQueryComponent(plusIsSpace = true) }
    if (path == "/nav") return NavigationRoute(from = params["from"], to = params["to"], building = params["building"])
    val teacherId = path.removePrefix("/settings/teacher/").takeIf { it != path && '/' !in it } ?: return null
    val name = params["name"]?.takeIf { it.isNotBlank() } ?: return null
    return TeacherScheduleRoute(
        displayName = name,
        fullTimeId = teacherId.toIntOrNull() ?: -1,
        fullTimeName = params["ftName"].orEmpty(),
        extramuralKey = params["exKey"].orEmpty(),
    )
}
