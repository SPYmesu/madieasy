package su.spyme.madieasy.ui.navigation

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
import su.spyme.madieasy.di.AppDependencies
import su.spyme.madieasy.openUrl
import su.spyme.madieasy.ui.strings.LocalStrings

/**
 * Начало query нашего webapp в WebView: `native=1` и аналитика приложения.
 * Страница считает человека тем же id, что и приложение, а при отказе от
 * аналитики ничего не шлёт (webapp/js/analytics-launch.js).
 *
 * `bridge` – версия мостика: 2 – есть `share(text, url)` (`appBridge` в
 * webapp/js/platform.js). У 1.0.x параметра нет, страница считает его 1.
 */
fun webAppQuery(): String {
    val analytics = AppDependencies.analytics
    val base = if (analytics.isEnabled()) "native=1&aid=${analytics.anonymousId}" else "native=1&analytics=0"
    return "$base&bridge=2"
}

/**
 * Управление историей WebView для кнопки «назад». WebView заполняет
 * лямбды своими методами; экран через них уводит WebView на предыдущую
 * страницу (список ← статья новостей) вместо выхода из экрана.
 */
class WebViewBackState {
    var canGoBack: () -> Boolean = { false }
    var goBack: () -> Unit = {}
}

/**
 * Что страница webapp просит у приложения (`appBridge` в webapp/js/platform.js):
 * «назад» с первого экрана и переход на другой свой экран (`#/nav?…`).
 */
class WebBridge(
    val onBack: () -> Unit,
    val onOpen: (hash: String) -> Unit,
)

/**
 * Тонкая обёртка над платформенным WebView. Используется экраном
 * indoor-навигации: мобилка показывает тот же `/nav`, что и WebApp,
 * поэтому весь UI маршрута живёт в `webapp/` и тащить его второй раз
 * через Compose Canvas нет смысла.
 *
 * Экземпляр WebView живёт, пока экран в стеке навигации (во ViewModel его
 * записи): при «назад», смене вкладки и повороте экрана страница не
 * грузится заново. Нужен экран со своим ViewModelStoreOwner — им служит
 * запись NavHost.
 *
 * @param url URL для загрузки.
 * @param onError зовётся, когда WebView не смог открыть страницу
 *  (нет сети, 404 от сервера, JS-исключение). Сообщение — для лога /
 *  fallback-UI.
 * @param backState если передан, WebView прописывает в него доступ к
 *  своей истории — чтобы экран мог сделать «назад» внутри WebView.
 * @param bridge если передан, странице доступен мостик к приложению.
 */
@Composable
expect fun MadiWebView(
    url: String,
    modifier: Modifier = Modifier,
    onError: (String) -> Unit = {},
    backState: WebViewBackState? = null,
    bridge: WebBridge? = null,
)

/**
 * Перехват системной кнопки «назад» (Android). На iOS — no-op: там
 * системной кнопки нет, назад делается стрелкой в topBar.
 */
@Composable
expect fun PlatformBackHandler(enabled: Boolean = true, onBack: () -> Unit)

/**
 * Экран с нашим webapp внутри [MadiWebView]: заголовок со стрелкой назад,
 * а если страница не открылась — [errorTitle], текст ошибки и кнопка
 * «открыть в браузере».
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WebScreen(
    title: String,
    url: String,
    errorTitle: String,
    onBack: (() -> Unit)?,
    backState: WebViewBackState? = null,
) {
    // Ошибку держим на конкретный адрес: без сброса одна неудачная
    // загрузка навсегда закрывала бы заглушкой уже открытую страницу.
    var lastError by remember(url) { mutableStateOf<String?>(null) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(title) },
                navigationIcon = {
                    if (onBack != null) IconButton(onClick = onBack) {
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
            lastError?.let { WebLoadError(errorTitle, it, url) }
        }
    }
}

/** Страница не открылась: что случилось и кнопка «открыть в браузере». */
@Composable
fun WebLoadError(title: String, error: String, url: String) {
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
                text = error,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(modifier = Modifier.height(16.dp))
            Button(onClick = { openUrl(url) }) {
                Text(LocalStrings.current.navOpenInBrowser)
            }
        }
    }
}
