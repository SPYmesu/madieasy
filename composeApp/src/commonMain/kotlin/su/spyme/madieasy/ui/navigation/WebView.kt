package su.spyme.madieasy.ui.navigation

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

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
 */
@Composable
expect fun MadiWebView(
    url: String,
    modifier: Modifier = Modifier,
    onError: (String) -> Unit = {},
)
