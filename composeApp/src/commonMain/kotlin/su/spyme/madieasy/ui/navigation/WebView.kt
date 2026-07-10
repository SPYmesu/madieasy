package su.spyme.madieasy.ui.navigation

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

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
 * Тонкая обёртка над платформенным WebView. Используется экраном
 * indoor-навигации: мобилка показывает тот же `/nav`, что и WebApp,
 * поэтому весь UI маршрута живёт в `webapp/` и тащить его второй раз
 * через Compose Canvas нет смысла.
 *
 * @param url URL для загрузки.
 * @param onError зовётся, когда WebView не смог открыть страницу
 *  (нет сети, 404 от proxy, JS-исключение). Сообщение — для лога /
 *  fallback-UI.
 * @param backState если передан, WebView прописывает в него доступ к
 *  своей истории — чтобы экран мог сделать «назад» внутри WebView.
 */
@Composable
expect fun MadiWebView(
    url: String,
    modifier: Modifier = Modifier,
    onError: (String) -> Unit = {},
    backState: WebViewBackState? = null,
)

/**
 * Перехват системной кнопки «назад» (Android). На iOS — no-op: там
 * системной кнопки нет, назад делается стрелкой в topBar.
 */
@Composable
expect fun PlatformBackHandler(enabled: Boolean = true, onBack: () -> Unit)
