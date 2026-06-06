package su.spyme.madieasy.ui.navigation

import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView

@Composable
actual fun MadiWebView(
    url: String,
    modifier: Modifier,
    onError: (String) -> Unit,
) {
    val errorCallback = remember(onError) { onError }
    AndroidView(
        modifier = modifier,
        factory = { context ->
            WebView(context).apply {
                setBackgroundColor(Color.TRANSPARENT)
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                // Не пускаем смешанный HTTP-контент: домен у нас под HTTPS,
                // а сторонние HTTP-ассеты в маршруте появиться не должны.
                settings.mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
                webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(
                        view: WebView,
                        request: WebResourceRequest,
                    ): Boolean {
                        val target = request.url ?: return false
                        // В нашем WebView живёт ровно один наш домен.
                        // Любой внешний переход открываем в системном
                        // браузере: пользователь явно куда-то переходит,
                        // и оставлять его в маленьком embed-вебвью неуместно.
                        if (target.host == Uri.parse(url).host) return false
                        val intent = Intent(Intent.ACTION_VIEW, target).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        runCatching { context.startActivity(intent) }
                        return true
                    }

                    override fun onReceivedError(
                        view: WebView,
                        request: WebResourceRequest,
                        error: WebResourceError,
                    ) {
                        // Игнорируем ошибки subresource-ов (картинки,
                        // favicon и т.п.) — только провал основного запроса
                        // экрана нас интересует.
                        if (!request.isForMainFrame) return
                        errorCallback("HTTP ${error.errorCode}: ${error.description}")
                    }
                }
                loadUrl(url)
            }
        },
        update = { view ->
            if (view.url != url) view.loadUrl(url)
        },
    )
}
