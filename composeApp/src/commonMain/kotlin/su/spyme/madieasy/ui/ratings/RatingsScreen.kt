package su.spyme.madieasy.ui.ratings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import io.ktor.http.encodeURLParameter
import su.spyme.madieasy.BuildInfo
import su.spyme.madieasy.analytics.TrackScreenView
import su.spyme.madieasy.ui.navigation.WebScreen
import su.spyme.madieasy.ui.strings.LocalStrings

/**
 * Рейтинги групп и платформ и список поддержавших — `webapp/screens/ratings.js`
 * в WebView, как новости: цифры и вид меняются на сервере без релиза.
 * Свою группу передаём в `?name=`, у WebView она своя и устаревшая.
 */
@Composable
fun RatingsScreen(
    groupName: String?,
    onBack: () -> Unit,
) {
    val s = LocalStrings.current
    TrackScreenView("Ratings")

    val url = remember(groupName) {
        BuildInfo.WEBAPP_URL.trimEnd('/') + "/?native=1" +
            (groupName?.let { "&name=" + it.encodeURLParameter() } ?: "") + "#/ratings"
    }

    WebScreen(
        title = s.text("ratingsMenu"),
        url = url,
        errorTitle = s.text("ratingsUnavailable"),
        onBack = onBack,
    )
}
