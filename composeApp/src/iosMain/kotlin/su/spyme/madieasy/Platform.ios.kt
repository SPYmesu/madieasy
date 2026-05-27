package su.spyme.madieasy

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import io.ktor.client.*
import io.ktor.client.engine.darwin.*
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.staticCFunction
import okio.Path.Companion.toPath
import platform.Foundation.NSDocumentDirectory
import platform.Foundation.NSFileManager
import platform.Foundation.NSString
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSURL
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.NSUserDomainMask
import platform.Foundation.create
import platform.Foundation.writeToFile
import platform.UIKit.UIActivityViewController
import platform.UIKit.UIApplication
import platform.UserNotifications.UNAuthorizationOptionAlert
import platform.UserNotifications.UNAuthorizationOptionBadge
import platform.UserNotifications.UNAuthorizationOptionSound
import platform.UserNotifications.UNUserNotificationCenter

@OptIn(ExperimentalForeignApi::class)
actual fun createDataStore(): DataStore<Preferences> {
    return PreferenceDataStoreFactory.createWithPath(
        produceFile = {
            val documentDirectory = NSFileManager.defaultManager.URLForDirectory(
                directory = NSDocumentDirectory,
                inDomain = NSUserDomainMask,
                appropriateForURL = null,
                create = false,
                error = null
            )!!
            "${documentDirectory.path}/madieasy_prefs.preferences_pb".toPath()
        }
    )
}

actual fun getAppVersion(): String = BuildInfo.VERSION_NAME

actual fun getAppBuildNumber(): String = BuildInfo.BUILD_NUMBER

actual fun openUrl(url: String) {
    val nsUrl = platform.Foundation.NSURL.URLWithString(url) ?: return
    platform.UIKit.UIApplication.sharedApplication.openURL(nsUrl)
}

actual fun refreshWidget() {
    // iOS WidgetKit: будет использовать WidgetCenter.shared.reloadAllTimelines(), когда реализуем
}

actual fun scheduleNotification(id: Int, title: String, body: String, triggerAtMillis: Long) {
    val center = UNUserNotificationCenter.currentNotificationCenter()
    val content = platform.UserNotifications.UNMutableNotificationContent().apply {
        setTitle(title)
        setBody(body)
        setSound(platform.UserNotifications.UNNotificationSound.defaultSound)
    }
    val nowMillis = platform.Foundation.NSDate().timeIntervalSince1970 * 1000
    val delaySeconds = ((triggerAtMillis - nowMillis) / 1000.0).coerceAtLeast(1.0)
    val trigger = platform.UserNotifications.UNTimeIntervalNotificationTrigger.triggerWithTimeInterval(
        delaySeconds, repeats = false
    )
    val request = platform.UserNotifications.UNNotificationRequest.requestWithIdentifier(
        id.toString(), content, trigger
    )
    center.addNotificationRequest(request, withCompletionHandler = null)
}

actual fun cancelAllNotifications() {
    UNUserNotificationCenter.currentNotificationCenter()
        .removeAllPendingNotificationRequests()
}

actual fun requestNotificationPermission() {
    UNUserNotificationCenter.currentNotificationCenter()
        .requestAuthorizationWithOptions(
            UNAuthorizationOptionAlert or UNAuthorizationOptionSound or UNAuthorizationOptionBadge
        ) { _, _ -> }
}

@OptIn(ExperimentalForeignApi::class)
actual fun shareText(text: String, fileName: String) {
    val path = NSTemporaryDirectory() + fileName
    (text as NSString).writeToFile(path, atomically = true, encoding = NSUTF8StringEncoding, error = null)
    val fileUrl = NSURL.fileURLWithPath(path)

    val scene = UIApplication.sharedApplication.connectedScenes.firstOrNull() as? platform.UIKit.UIWindowScene
    val rootVc = scene?.windows?.firstOrNull { (it as? platform.UIKit.UIWindow)?.isKeyWindow == true }
        ?.let { (it as platform.UIKit.UIWindow).rootViewController }
        ?: UIApplication.sharedApplication.keyWindow?.rootViewController
        ?: return
    val activityVc = UIActivityViewController(
        activityItems = listOf(fileUrl),
        applicationActivities = null
    )
    rootVc.presentViewController(activityVc, animated = true, completion = null)
}

actual fun createHttpClient(block: HttpClientConfig<*>.() -> Unit): HttpClient {
    return HttpClient(Darwin) {
        engine {
            configureRequest {
                setAllowsCellularAccess(true)
            }
        }
        block()
    }
}

// NWPathMonitor из iOS Network framework только асинхронный; держать живой монитор
// всё время жизни приложения — лишняя сложность, которая пока не нужна. Вернуть
// "unknown" нормально — покрытие на Android уже есть, а webapp может прочитать
// navigator.connection из JS отдельным проходом позже.
@OptIn(ExperimentalForeignApi::class)
actual fun millisSinceStart(): Long {
    // ProcessInfo.systemUptime возвращает секунды с момента загрузки; нам нужны секунды
    // с момента старта процесса. У NSProcessInfo нет аксессора "время старта
    // процесса"; ближайшее — Date() в момент static init, захвачен ниже.
    val now = platform.Foundation.NSDate().timeIntervalSince1970
    return ((now - iosLaunchEpochSec) * 1000).toLong().coerceAtLeast(0)
}

private val iosLaunchEpochSec: Double = platform.Foundation.NSDate().timeIntervalSince1970

actual fun networkType(): String = "unknown"

actual fun platformShortName(): String = "ios"

actual fun getPlatformName(): String {
    val device = platform.UIKit.UIDevice.currentDevice
    return "iOS ${device.systemVersion}"
}

private var iosCrashHandlerInstalled = false

actual fun installAnalyticsCrashHandler() {
    if (iosCrashHandlerInstalled) return
    iosCrashHandlerInstalled = true
    // iOS отдаёт нам NSException через NSSetUncaughtExceptionHandler, но
    // Kotlin/Native ставит свой обработчик для крашей Kotlin'а. Мы
    // дополнительно ловим NSException через NSSetUncaughtException
    // Handler — Kotlin/Native сам пробросит её в KotlinException.
    // Корутинные ошибки покрываются отдельным CoroutineExceptionHandler
    // выше по стеку.
    platform.Foundation.NSSetUncaughtExceptionHandler(
        staticCFunction { exception ->
            val name = exception?.name ?: "NSException"
            val reason = exception?.reason ?: ""
            val msg = "$name: $reason"
            // Async-работа из такого обработчика запрещена (он
            // практически в signal-контексте). Максимум, что можем —
            // положить событие в in-memory очередь аналитики. Когда
            // ОС снесёт процесс, не успевший улететь батч потеряется.
            runCatching {
                su.spyme.madieasy.di.AppDependencies.analytics.error(
                    error = Throwable(msg),
                    screen = "uncaught:NSException",
                )
            }
        }
    )
}
