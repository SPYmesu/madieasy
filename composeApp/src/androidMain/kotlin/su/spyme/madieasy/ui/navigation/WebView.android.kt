package su.spyme.madieasy.ui.navigation

import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView

@Composable
actual fun MadiWebView(
    url: String,
    modifier: Modifier,
    onError: (String) -> Unit,
    backState: WebViewBackState?,
    bridge: WebBridge?,
) {
    val errorCallback = remember(onError) { onError }
    AndroidView(
        modifier = modifier,
        factory = { context ->
            val webView = WebView(context).apply {
                // AndroidView по умолчанию даёт WRAP_CONTENT, и при такой высоте
                // WebView считает vh от нуля — экран маршрута схлопывался.
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                )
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
                if (bridge != null) {
                    // Методы зовутся из потока JavaBridge — в UI-поток.
                    val main = Handler(Looper.getMainLooper())
                    addJavascriptInterface(object {
                        @JavascriptInterface
                        fun back() { main.post { bridge.onBack() } }

                        @JavascriptInterface
                        fun open(hash: String) { main.post { bridge.onOpen(hash) } }
                    }, "MadiEasyApp")
                }
                tag = url
                loadUrl(url)
            }
            backState?.let { bs ->
                bs.canGoBack = { webView.canGoBack() }
                bs.goBack = { webView.goBack() }
            }
            webView
        },
        update = { view ->
            // Сравниваем с тем, что просили загрузить в прошлый раз, а не с
            // текущим адресом: страница сама меняет его через
            // history.replaceState, когда пользователь правит маршрут, — и
            // сверка с view.url возвращала бы исходный маршрут на каждой
            // рекомпозиции.
            if (view.tag != url) {
                view.tag = url
                view.loadUrl(url)
            }
        },
    )
}

@Composable
actual fun PlatformBackHandler(enabled: Boolean, onBack: () -> Unit) {
    BackHandler(enabled = enabled, onBack = onBack)
}
