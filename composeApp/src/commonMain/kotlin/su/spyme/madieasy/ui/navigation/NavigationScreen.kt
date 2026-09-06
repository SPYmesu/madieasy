package su.spyme.madieasy.ui.navigation

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import su.spyme.madieasy.ui.strings.LocalStrings

/**
 * Экран маршрута indoor-навигации. Внутри — наш `webapp/screens/navigation.js`
 * через [MadiWebView]. Параметры `from`/`to` пробрасываем в URL.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NavigationScreen(
    from: String?,
    to: String?,
    onBack: () -> Unit,
) {
    val s = LocalStrings.current
    TrackScreenView("Navigation")

    val url = remember(from, to) { buildNavUrl(from, to) }
    // Ошибку держим на конкретный адрес: без сброса одна неудачная
    // загрузка навсегда закрывала бы заглушкой уже открытую карту.
    var lastError by remember(url) { mutableStateOf<String?>(null) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(s.navigationTitle) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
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
            )
            val err = lastError
            if (err != null) {
                NavigationErrorFallback(
                    message = err,
                    openInBrowserLabel = s.navOpenInBrowser,
                    onOpenInBrowser = { openUrl(url) },
                    title = s.navFloorLoadFailed,
                )
            }
        }
    }
}

@Composable
private fun NavigationErrorFallback(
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
