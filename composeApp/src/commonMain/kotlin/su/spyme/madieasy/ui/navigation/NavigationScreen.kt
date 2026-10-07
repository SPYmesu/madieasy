package su.spyme.madieasy.ui.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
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
    onBack: () -> Unit,
) {
    val s = LocalStrings.current
    TrackScreenView("Navigation")

    val url = remember(from, to) { buildNavUrl(from, to) }
    WebScreen(
        title = s.navigationTitle,
        url = url,
        errorTitle = s.navFloorLoadFailed,
        onBack = onBack,
    )
}

private fun buildNavUrl(from: String?, to: String?): String {
    val params = buildList {
        if (!from.isNullOrBlank()) add("from=" + urlEncode(from))
        if (!to.isNullOrBlank()) add("to=" + urlEncode(to))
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

private fun urlEncode(s: String): String = buildString {
    for (byte in s.encodeToByteArray()) {
        val b = byte.toInt() and 0xFF
        val ch = b.toChar()
        if (ch in 'a'..'z' || ch in 'A'..'Z' || ch in '0'..'9' ||
            ch == '-' || ch == '_' || ch == '.' || ch == '~'
        ) {
            append(ch)
        } else {
            append('%')
            append(b.toString(16).uppercase().padStart(2, '0'))
        }
    }
}
