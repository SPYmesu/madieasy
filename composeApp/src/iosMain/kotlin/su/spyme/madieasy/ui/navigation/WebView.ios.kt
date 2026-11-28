package su.spyme.madieasy.ui.navigation

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.interop.UIKitView
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCSignatureOverride
import platform.CoreGraphics.CGRectMake
import platform.Foundation.NSError
import platform.Foundation.NSURL
import platform.Foundation.NSURLErrorCancelled
import platform.Foundation.NSURLRequest
import platform.WebKit.WKNavigation
import platform.WebKit.WKNavigationAction
import platform.WebKit.WKNavigationActionPolicy
import platform.WebKit.WKNavigationDelegateProtocol
import su.spyme.madieasy.openUrl
import su.spyme.madieasy.shareLink
import platform.WebKit.WKScriptMessage
import platform.WebKit.WKScriptMessageHandlerProtocol
import platform.WebKit.WKUserContentController
import platform.WebKit.WKWebView
import platform.WebKit.WKWebViewConfiguration
import platform.WebKit.WKWebpagePreferences
import platform.darwin.NSObject

private const val BRIDGE = "madiEasy"
private val EXTERNAL_SCHEMES = setOf("http", "https", "mailto", "tel")

/**
 * WebView экрана, пока экран в стеке — как на Android: на возврате страница
 * не грузится заново. Колбэки — текущего показа экрана.
 */
private class WebViewHolder : ViewModel() {
    var webView: WKWebView? = null
    // navigationDelegate WKWebView держит слабой ссылкой — держим сами.
    var delegate: NSObject? = null
    var onError: (String) -> Unit = {}
    var bridge: WebBridge? = null
    // Что просили загрузить в прошлый раз. Сверяться с текущим адресом
    // страницы нельзя: она меняет его через history.replaceState, когда
    // пользователь правит маршрут, и любая рекомпозиция возвращала бы
    // исходный.
    var lastRequested: String? = null

    override fun onCleared() {
        // Обработчик мостика контроллер держит сильной ссылкой: без этого
        // WKWebView вместе с ним не освободился бы никогда.
        webView?.configuration?.userContentController?.removeScriptMessageHandlerForName(BRIDGE)
        webView?.removeFromSuperview()
    }
}

@OptIn(ExperimentalForeignApi::class)
@Composable
actual fun MadiWebView(
    url: String,
    modifier: Modifier,
    onError: (String) -> Unit,
    backState: WebViewBackState?,
    bridge: WebBridge?,
) {
    val holder = viewModel { WebViewHolder() }
    holder.onError = onError
    holder.bridge = bridge
    UIKitView(
        modifier = modifier,
        factory = {
            val webView = holder.webView?.also { it.removeFromSuperview() }
                ?: createWebView(holder, withBridge = bridge != null).also { holder.webView = it }
            backState?.let { bs ->
                bs.canGoBack = { webView.canGoBack }
                bs.goBack = { webView.goBack() }
            }
            webView
        },
        update = { webView ->
            if (holder.lastRequested != url) {
                val nsUrl = NSURL.URLWithString(url) ?: return@UIKitView
                holder.lastRequested = url
                webView.loadRequest(NSURLRequest.requestWithURL(nsUrl))
            }
        },
    )
}

@OptIn(ExperimentalForeignApi::class)
private fun createWebView(holder: WebViewHolder, withBridge: Boolean): WKWebView {
    val pagePrefs = WKWebpagePreferences().apply { allowsContentJavaScript = true }
    val config = WKWebViewConfiguration().apply { defaultWebpagePreferences = pagePrefs }
    if (withBridge) {
        // window.webkit.messageHandlers.madiEasy.postMessage('back' | 'open:#/nav?…' | 'share:<url>\n<текст>')
        val handler = object : NSObject(), WKScriptMessageHandlerProtocol {
            override fun userContentController(
                userContentController: WKUserContentController,
                didReceiveScriptMessage: WKScriptMessage,
            ) {
                val body = didReceiveScriptMessage.body as? String ?: return
                if (body.startsWith("share:")) {
                    val payload = body.removePrefix("share:")
                    shareLink(text = payload.substringAfter('\n', ""), url = payload.substringBefore('\n'))
                    return
                }
                val bridge = holder.bridge ?: return
                if (body == "back") bridge.onBack()
                else if (body.startsWith("open:")) bridge.onOpen(body.removePrefix("open:"))
            }
        }
        config.userContentController.addScriptMessageHandler(handler, name = BRIDGE)
    }
    val webView = WKWebView(frame = CGRectMake(0.0, 0.0, 0.0, 0.0), configuration = config)
    val delegate = object : NSObject(), WKNavigationDelegateProtocol {
        // Как shouldOverrideUrlLoading на Android: в WebView живёт только наш
        // домен, внешние ссылки (новости, сайты кафедр) уходят в Safari — иначе
        // чужой сайт открылся бы без адресной строки и с доступом к мостику.
        override fun webView(
            webView: WKWebView,
            decidePolicyForNavigationAction: WKNavigationAction,
            decisionHandler: (WKNavigationActionPolicy) -> Unit,
        ) {
            val target = decidePolicyForNavigationAction.request.URL
            val ownHost = holder.lastRequested?.let { NSURL.URLWithString(it)?.host }
            val mainFrame = decidePolicyForNavigationAction.targetFrame?.mainFrame ?: true
            val scheme = target?.scheme?.lowercase()
            // Файлы «Материалов кафедр» — в Safari: там их можно сохранить и открыть в другом приложении.
            if (target != null && target.host == ownHost && target.path.orEmpty().startsWith("/api/materials/")) {
                target.absoluteString?.let { openUrl(it) }
                decisionHandler(WKNavigationActionPolicy.WKNavigationActionPolicyCancel)
                return
            }
            if (target == null || !mainFrame || scheme == "about" || target.host == ownHost) {
                decisionHandler(WKNavigationActionPolicy.WKNavigationActionPolicyAllow)
                return
            }
            if (scheme in EXTERNAL_SCHEMES) target.absoluteString?.let { openUrl(it) }
            decisionHandler(WKNavigationActionPolicy.WKNavigationActionPolicyCancel)
        }

        @ObjCSignatureOverride
        override fun webView(
            webView: WKWebView,
            didFailNavigation: WKNavigation?,
            withError: NSError,
        ) {
            // Отменённая загрузка (новый loadRequest поверх идущего) — не ошибка.
            if (withError.code == NSURLErrorCancelled) return
            holder.onError(withError.localizedDescription)
        }

        @ObjCSignatureOverride
        override fun webView(
            webView: WKWebView,
            didFailProvisionalNavigation: WKNavigation?,
            withError: NSError,
        ) {
            if (withError.code == NSURLErrorCancelled) return
            holder.onError(withError.localizedDescription)
        }
    }
    holder.delegate = delegate
    webView.navigationDelegate = delegate
    return webView
}

@Composable
actual fun PlatformBackHandler(enabled: Boolean, onBack: () -> Unit) {
    // На iOS системной кнопки «назад» нет — назад делается стрелкой в topBar.
}
