package su.spyme.madieasy.ui.materials

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import io.ktor.http.encodeURLParameter
import su.spyme.madieasy.BuildInfo
import su.spyme.madieasy.analytics.TrackScreenView
import su.spyme.madieasy.ui.navigation.PlatformBackHandler
import su.spyme.madieasy.ui.navigation.WebScreen
import su.spyme.madieasy.ui.navigation.WebViewBackState
import su.spyme.madieasy.ui.navigation.webAppQuery
import su.spyme.madieasy.ui.strings.LocalStrings

/**
 * «Материалы кафедр» — копия документов с madi.ru. Внутри — `webapp/screens/materials.js`
 * через WebView, как новости: поиск и список живут на сервере и в webapp.
 * [kafedra] — сразу документы одной кафедры (из карточки пары).
 */
@Composable
fun MaterialsScreen(
    kafedra: String,
    onBack: () -> Unit,
) {
    val s = LocalStrings.current
    TrackScreenView("Materials")

    val url = remember(kafedra) {
        val hash = if (kafedra.isEmpty()) "#/materials" else "#/materials?kafedra=" + kafedra.encodeURLParameter()
        BuildInfo.WEBAPP_URL.trimEnd('/') + "/?" + webAppQuery() + hash
    }

    // «Назад» сначала по истории WebView (документы кафедры ← список кафедр).
    val backState = remember { WebViewBackState() }
    val handleBack = { if (backState.canGoBack()) backState.goBack() else onBack() }
    PlatformBackHandler { handleBack() }

    WebScreen(
        title = kafedra.ifEmpty { s.text("materialsMenu") },
        url = url,
        errorTitle = s.text("materialsLoadFailed"),
        onBack = handleBack,
        backState = backState,
    )
}
