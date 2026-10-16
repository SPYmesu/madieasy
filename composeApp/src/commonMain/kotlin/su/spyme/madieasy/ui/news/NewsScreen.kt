package su.spyme.madieasy.ui.news

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import su.spyme.madieasy.BuildInfo
import su.spyme.madieasy.analytics.TrackScreenView
import su.spyme.madieasy.ui.navigation.MadiWebView
import su.spyme.madieasy.ui.navigation.PlatformBackHandler
import su.spyme.madieasy.ui.navigation.WebScreen
import su.spyme.madieasy.ui.navigation.WebViewBackState
import su.spyme.madieasy.ui.navigation.webAppQuery
import su.spyme.madieasy.ui.strings.LocalStrings

/**
 * Экран новостей. Внутри — наш `webapp/screens/news.js` через [MadiWebView]:
 * мобилка показывает тот же `/#/news`, что и WebApp, поэтому весь рендер
 * Markdown/HTML живёт в `webapp/` и дублировать его в Compose незачем.
 */
@Composable
fun NewsScreen(
    onBack: () -> Unit,
) {
    val s = LocalStrings.current
    TrackScreenView("News")

    // Новости — прод-фича; берём основной webapp-хост, НЕ nav.url (иначе
    // локальный dev-адрес навигации оставляет новости пустыми на телефоне).
    // ?native=1 — чтобы webapp не рисовал свой topBar под нашим TopAppBar.
    val url = remember { BuildInfo.WEBAPP_URL.trimEnd('/') + "/?" + webAppQuery() + "#/news" }

    // Кнопка «назад» сначала уводит WebView назад по истории (список ←
    // открытая новость) и только с корня выходит из экрана.
    val backState = remember { WebViewBackState() }
    val handleBack = { if (backState.canGoBack()) backState.goBack() else onBack() }
    PlatformBackHandler { handleBack() }

    WebScreen(
        title = s.newsTitle,
        url = url,
        errorTitle = s.newsLoadFailed,
        onBack = handleBack,
        backState = backState,
    )
}
