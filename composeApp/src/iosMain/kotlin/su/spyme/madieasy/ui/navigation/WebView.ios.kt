package su.spyme.madieasy.ui.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.interop.UIKitView
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCSignatureOverride
import platform.CoreGraphics.CGRectMake
import platform.Foundation.NSError
import platform.Foundation.NSURL
import platform.Foundation.NSURLRequest
import platform.WebKit.WKNavigation
import platform.WebKit.WKNavigationDelegateProtocol
import platform.WebKit.WKScriptMessage
import platform.WebKit.WKScriptMessageHandlerProtocol
import platform.WebKit.WKUserContentController
import platform.WebKit.WKWebView
import platform.WebKit.WKWebViewConfiguration
import platform.WebKit.WKWebpagePreferences
import platform.darwin.NSObject

@OptIn(ExperimentalForeignApi::class)
@Composable
actual fun MadiWebView(
    url: String,
    modifier: Modifier,
    onError: (String) -> Unit,
    backState: WebViewBackState?,
    bridge: WebBridge?,
) {
    val errorCallback = remember(onError) { onError }
    // Что просили загрузить в прошлый раз. Сверяться с текущим адресом
    // страницы нельзя: она меняет его через history.replaceState, когда
    // пользователь правит маршрут, и любая рекомпозиция возвращала бы
    // исходный.
    val lastRequested = remember { arrayOfNulls<String>(1) }
    UIKitView(
        modifier = modifier,
        factory = {
            val pagePrefs = WKWebpagePreferences().apply { allowsContentJavaScript = true }
            val config = WKWebViewConfiguration().apply { defaultWebpagePreferences = pagePrefs }
            if (bridge != null) {
                // window.webkit.messageHandlers.madiEasy.postMessage('back' | 'open:#/nav?…')
                val handler = object : NSObject(), WKScriptMessageHandlerProtocol {
                    override fun userContentController(
                        userContentController: WKUserContentController,
                        didReceiveScriptMessage: WKScriptMessage,
                    ) {
                        val body = didReceiveScriptMessage.body as? String ?: return
                        if (body == "back") bridge.onBack()
                        else if (body.startsWith("open:")) bridge.onOpen(body.removePrefix("open:"))
                    }
                }
                config.userContentController.addScriptMessageHandler(handler, name = "madiEasy")
            }
            val webView = WKWebView(frame = CGRectMake(0.0, 0.0, 0.0, 0.0), configuration = config)
            webView.navigationDelegate = object : NSObject(), WKNavigationDelegateProtocol {
                @ObjCSignatureOverride
                override fun webView(
                    webView: WKWebView,
                    didFailNavigation: WKNavigation?,
                    withError: NSError,
                ) {
                    errorCallback(withError.localizedDescription)
                }

                @ObjCSignatureOverride
                override fun webView(
                    webView: WKWebView,
                    didFailProvisionalNavigation: WKNavigation?,
                    withError: NSError,
                ) {
                    errorCallback(withError.localizedDescription)
                }
            }
            val nsUrl = NSURL.URLWithString(url)
            if (nsUrl != null) {
                lastRequested[0] = url
                webView.loadRequest(NSURLRequest.requestWithURL(nsUrl))
            }
            backState?.let { bs ->
                bs.canGoBack = { webView.canGoBack }
                bs.goBack = { webView.goBack() }
            }
            webView
        },
        update = { webView ->
            if (lastRequested[0] != url) {
                val nsUrl = NSURL.URLWithString(url) ?: return@UIKitView
                lastRequested[0] = url
                webView.loadRequest(NSURLRequest.requestWithURL(nsUrl))
            }
        },
    )
}

@Composable
actual fun PlatformBackHandler(enabled: Boolean, onBack: () -> Unit) {
    // На iOS системной кнопки «назад» нет — назад делается стрелкой в topBar.
}
