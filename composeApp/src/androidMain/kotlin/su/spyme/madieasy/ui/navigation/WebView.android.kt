package su.spyme.madieasy.ui.navigation

import android.app.Activity
import android.content.Intent
import android.content.MutableContextWrapper
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.compose.viewModel
import su.spyme.madieasy.shareLink

/**
 * WebView экрана, пока экран в стеке. NavHost убирает экран из композиции
 * при переходе дальше и при смене вкладки — без этого страница на возврате
 * грузилась бы заново и теряла правки маршрута. Колбэки — текущего показа
 * экрана: он кладёт сюда свои при каждой композиции.
 */
private class WebViewHolder : ViewModel() {
    var webView: WebView? = null
    var onError: (String) -> Unit = {}
    var bridge: WebBridge? = null

    override fun onCleared() {
        webView?.let {
            (it.parent as? ViewGroup)?.removeView(it)
            it.destroy()
        }
    }
}

/** Сколько страниц на экране: при переходе новая появляется раньше, чем уходит прежняя. */
private var resizing = 0

/**
 * До Android 11 отступ под клавиатуру приходит, только если окно под неё ужимается. Включаем это лишь
 * на время страницы: остальным экранам там помогает сдвиг окна системой.
 */
@Composable
private fun ResizeForKeyboard() {
    val window = (LocalContext.current as? Activity)?.window
    if (window == null || Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) return
    DisposableEffect(window) {
        resizing++
        @Suppress("DEPRECATION")
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        onDispose {
            if (--resizing == 0) window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_UNSPECIFIED)
        }
    }
}

@Composable
actual fun MadiWebView(
    url: String,
    modifier: Modifier,
    onError: (String) -> Unit,
    backState: WebViewBackState?,
    bridge: WebBridge?,
) {
    if (bridge != null) ResizeForKeyboard()
    val holder = viewModel { WebViewHolder() }
    holder.onError = onError
    holder.bridge = bridge
    // WebView живёт во ViewModel дольше экрана: без этого она держит Activity через baseContext.
    val appContext = LocalContext.current.applicationContext
    DisposableEffect(holder) {
        onDispose { (holder.webView?.context as? MutableContextWrapper)?.baseContext = appContext }
    }
    AndroidView(
        modifier = modifier,
        factory = { context ->
            val webView = holder.webView?.also {
                (it.parent as? ViewGroup)?.removeView(it)
                // Activity пересоздаётся при повороте экрана — WebView переезжает в новую.
                (it.context as MutableContextWrapper).baseContext = context
            } ?: createWebView(MutableContextWrapper(context), url, holder, withBridge = bridge != null)
                .also { holder.webView = it }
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

private fun createWebView(
    context: MutableContextWrapper,
    url: String,
    holder: WebViewHolder,
    withBridge: Boolean,
) = WebView(context).apply {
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
            // Переходы внутри фрейма наружу не выпускаем — внешнее приложение
            // открывается только по действию в самой странице.
            if (!request.isForMainFrame) return false
            // Файлы «Материалов кафедр» — системе: WebView не показывает PDF и DOCX.
            if (target.host == Uri.parse(url).host && target.path.orEmpty().startsWith(MATERIAL_FILES)) {
                runCatching { view.context.startActivity(Intent(Intent.ACTION_VIEW, target).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                return true
            }
            // В нашем WebView живёт ровно один наш домен.
            // Любой внешний переход открываем в системном
            // браузере: пользователь явно куда-то переходит,
            // и оставлять его в маленьком embed-вебвью неуместно.
            if (target.host == Uri.parse(url).host) return false
            // intent:, file: и прочее в ACTION_VIEW не отдаём: страница могла бы
            // запускать чужие приложения. Почта и телефон — контакты кафедр.
            if (target.scheme?.lowercase() !in EXTERNAL_SCHEMES) return true
            val intent = Intent(Intent.ACTION_VIEW, target).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            runCatching { view.context.startActivity(intent) }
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
            holder.onError("HTTP ${error.errorCode}: ${error.description}")
        }

        // Система убила процесс рендерера (нехватка памяти). Без обработки
        // падает всё приложение; мёртвый WebView выбрасываем, и при следующем
        // заходе на экран создастся новый.
        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            if (holder.webView === view) holder.webView = null
            (view.parent as? ViewGroup)?.removeView(view)
            view.destroy()
            holder.onError("WebView renderer gone")
            return true
        }
    }
    if (withBridge) {
        // Методы зовутся из потока JavaBridge — в UI-поток.
        val main = Handler(Looper.getMainLooper())
        addJavascriptInterface(object {
            @JavascriptInterface
            fun back() { main.post { holder.bridge?.let { it.onBack() } } }

            @JavascriptInterface
            fun open(hash: String) { main.post { holder.bridge?.let { it.onOpen(hash) } } }

            // В WebView нет navigator.share – системное «Поделиться» даёт приложение.
            @JavascriptInterface
            fun share(text: String, url: String) { main.post { shareLink(text, url) } }
        }, "MadiEasyApp")
    }
    tag = url
    loadUrl(url)
}

private val EXTERNAL_SCHEMES = setOf("http", "https", "mailto", "tel")
private const val MATERIAL_FILES = "/api/materials/"

@Composable
actual fun PlatformBackHandler(enabled: Boolean, onBack: () -> Unit) {
    BackHandler(enabled = enabled, onBack = onBack)
}
