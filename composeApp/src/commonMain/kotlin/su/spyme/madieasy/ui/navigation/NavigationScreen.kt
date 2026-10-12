package su.spyme.madieasy.ui.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import io.ktor.http.encodeURLParameter
import su.spyme.madieasy.BuildInfo
import su.spyme.madieasy.analytics.TrackScreenView
import su.spyme.madieasy.ui.strings.LocalStrings

/**
 * Экран маршрута indoor-навигации. Внутри — наш `webapp/screens/navigation.js`
 * через [MadiWebView]. Параметры `from`/`to` пробрасываем в URL.
 */
@Composable
fun NavigationScreen(
    from: String?,
    to: String?,
    onBack: (() -> Unit)?,
) {
    val s = LocalStrings.current
    TrackScreenView("Navigation")

    val url = remember(from, to) { buildNavUrl(from, to) }
    WebScreen(
        title = if (to.isNullOrBlank()) s.text("tabNavigator") else s.navigationTitle,
        url = url,
        errorTitle = s.navFloorLoadFailed,
        onBack = onBack,
    )
}

private fun buildNavUrl(from: String?, to: String?): String {
    val params = buildList {
        if (!from.isNullOrBlank()) add("from=" + from.encodeURLParameter())
        if (!to.isNullOrBlank()) add("to=" + to.encodeURLParameter())
    }
    return buildString {
        append(BuildInfo.NAV_WEBAPP_URL.trimEnd('/'))
        // ?native=1 (в query, до #) — webapp не рисует свой topBar под нашим
        // TopAppBar. from/to — это уже квери самого хэш-роута (#/nav?from=…).
        append("/?native=1#/nav")
        if (params.isNotEmpty()) {
            append('?')
            append(params.joinToString("&"))
        }
    }
}
