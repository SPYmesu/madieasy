package su.spyme.madieasy.ui.news

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import su.spyme.madieasy.BuildInfo
import su.spyme.madieasy.analytics.TrackScreenView
import su.spyme.madieasy.openUrl
import su.spyme.madieasy.ui.navigation.MadiWebView
import su.spyme.madieasy.ui.navigation.PlatformBackHandler
import su.spyme.madieasy.ui.navigation.WebViewBackState
import su.spyme.madieasy.ui.strings.LocalStrings

/**
 * Экран новостей. Внутри — наш `webapp/screens/news.js` через [MadiWebView]:
 * мобилка показывает тот же `/#/news`, что и WebApp, поэтому весь рендер
 * Markdown/HTML живёт в `webapp/` и дублировать его в Compose незачем.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NewsScreen(
    onBack: () -> Unit,
) {
    val s = LocalStrings.current
    TrackScreenView("News")

    // Новости — прод-фича; берём основной webapp-хост, НЕ nav.url (иначе
    // локальный dev-адрес навигации оставляет новости пустыми на телефоне).
    // ?native=1 — чтобы webapp не рисовал свой topBar под нашим TopAppBar.
    val url = remember { BuildInfo.WEBAPP_URL.trimEnd('/') + "/?native=1#/news" }
    var lastError by remember { mutableStateOf<String?>(null) }

    // Кнопка «назад» сначала уводит WebView назад по истории (список ←
    // открытая новость) и только с корня выходит из экрана.
    val backState = remember { WebViewBackState() }
    val handleBack = { if (backState.canGoBack()) backState.goBack() else onBack() }
    PlatformBackHandler { handleBack() }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(s.newsTitle) },
                navigationIcon = {
                    IconButton(onClick = handleBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null)
                    }
                },
            )
        },
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            MadiWebView(
                url = url,
                modifier = Modifier.fillMaxSize(),
                onError = { lastError = it },
                backState = backState,
            )
            val err = lastError
            if (err != null) {
                NewsErrorFallback(
                    title = s.newsLoadFailed,
                    message = err,
                    openInBrowserLabel = s.navOpenInBrowser,
                    onOpenInBrowser = { openUrl(url) },
                )
            }
        }
    }
}

@Composable
private fun NewsErrorFallback(
    title: String,
    message: String,
    openInBrowserLabel: String,
    onOpenInBrowser: () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Text(text = title, style = MaterialTheme.typography.titleMedium)
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(modifier = Modifier.height(16.dp))
            Button(onClick = onOpenInBrowser) {
                Text(openInBrowserLabel)
            }
        }
    }
}
