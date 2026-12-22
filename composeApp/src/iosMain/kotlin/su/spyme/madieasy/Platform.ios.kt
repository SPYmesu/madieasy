package su.spyme.madieasy

import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import io.ktor.client.*
import io.ktor.client.engine.darwin.*
import kotlinx.cinterop.CFunction
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.invoke
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.staticCFunction
import kotlinx.cinterop.useContents
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.datetime.Clock
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okio.Path.Companion.toPath
import platform.Foundation.NSBundle
import platform.Foundation.NSDocumentDirectory
import platform.Foundation.NSFileManager
import platform.Foundation.NSISOLatin1StringEncoding
import platform.Foundation.stringWithContentsOfFile
import platform.posix.RTLD_NOW
import platform.posix.dlopen
import platform.posix.dlsym
import su.spyme.madieasy.widget.loadWidgetSnapshot
import platform.Foundation.NSString
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSURL
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.NSUserDomainMask
import platform.Foundation.create
import platform.Foundation.writeToFile
import platform.UIKit.UIActivityViewController
import platform.UIKit.UIApplication
import platform.UIKit.popoverPresentationController
import platform.UserNotifications.UNAuthorizationOptionAlert
import platform.UserNotifications.UNAuthorizationOptionBadge
import platform.UserNotifications.UNAuthorizationOptionSound
import platform.UserNotifications.UNUserNotificationCenter

@OptIn(ExperimentalForeignApi::class)
actual fun createDataStore(): DataStore<Preferences> {
    return PreferenceDataStoreFactory.createWithPath(
        // Повреждённый файл настроек не должен ронять каждый запуск: начинаем с чистого.
        corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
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

actual fun openUrl(url: String) {
    val nsUrl = platform.Foundation.NSURL.URLWithString(url) ?: return
    // Старый openURL(_:) в сборке с SDK iOS 18 ничего не открывает.
    platform.UIKit.UIApplication.sharedApplication
        .openURL(nsUrl, options = emptyMap<Any?, Any>(), completionHandler = null)
}

private val widgetScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
private var widgetJob: Job? = null
private val widgetJson = Json { encodeDefaults = true }

/**
 * Пишет снимок виджета в общий контейнер App Group и просит WidgetKit его
 * перечитать. WidgetCenter — только Swift, поэтому перезагрузку делает
 * Swift-функция `madieasy_reload_widgets` (iosApp/iosApp/WidgetReload.swift),
 * найденная через dlsym. Вызовы за секунду схлопываются в один.
 */
@OptIn(ExperimentalForeignApi::class)
actual fun refreshWidget() {
    widgetJob?.cancel()
    widgetJob = widgetScope.launch {
        delay(1_000)
        val dir = NSFileManager.defaultManager
            .containerURLForSecurityApplicationGroupIdentifier(appGroupId())?.path ?: return@launch
        // Две недели: если приложение долго не открывать, виджет живёт на этом снимке.
        val json = widgetJson.encodeToString(loadWidgetSnapshot(days = 14))
        (json as NSString).writeToFile("$dir/widget.json", atomically = true, encoding = NSUTF8StringEncoding, error = null)
        dlsym(dlopen(null, RTLD_NOW), "madieasy_reload_widgets")
            ?.reinterpret<CFunction<() -> Unit>>()?.invoke()
    }
}

/**
 * При подписи бесплатным Apple ID xtool переименовывает App Group, так что
 * настоящий id берём из своего профиля; так же делает и виджет.
 */
@OptIn(ExperimentalForeignApi::class)
private fun appGroupId(): String {
    val path = NSBundle.mainBundle.pathForResource("embedded", "mobileprovision")
    val text = path?.let { NSString.stringWithContentsOfFile(it, NSISOLatin1StringEncoding, null) }
    return text?.substringAfter("<key>com.apple.security.application-groups</key>", "")
        ?.substringAfter("<string>", "")?.substringBefore("</string>")
        ?.takeIf { it.isNotEmpty() } ?: "group.su.spyme.madieasy"
}

actual fun scheduleNotification(id: Int, title: String, body: String, triggerAtMillis: Long) {
    val center = UNUserNotificationCenter.currentNotificationCenter()
    val content = platform.UserNotifications.UNMutableNotificationContent().apply {
        setTitle(title)
        setBody(body)
        setSound(platform.UserNotifications.UNNotificationSound.defaultSound)
    }
    val nowMillis = Clock.System.now().toEpochMilliseconds()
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

actual suspend fun notificationsAllowed(): Boolean = kotlin.coroutines.suspendCoroutine { cont ->
    UNUserNotificationCenter.currentNotificationCenter().getNotificationSettingsWithCompletionHandler { settings ->
        val status = settings?.authorizationStatus
        cont.resumeWith(Result.success(
            status == platform.UserNotifications.UNAuthorizationStatusAuthorized ||
                status == platform.UserNotifications.UNAuthorizationStatusProvisional
        ))
    }
}

actual fun openNotificationSettings() {
    openUrl(platform.UIKit.UIApplicationOpenSettingsURLString)
}

@OptIn(ExperimentalForeignApi::class)
actual fun shareText(text: String, fileName: String) {
    val path = NSTemporaryDirectory() + fileName
    (text as NSString).writeToFile(path, atomically = true, encoding = NSUTF8StringEncoding, error = null)
    val fileUrl = NSURL.fileURLWithPath(path)

    val scene = UIApplication.sharedApplication.connectedScenes.firstOrNull() as? platform.UIKit.UIWindowScene
    val rootVc = scene?.windows?.firstOrNull { (it as? platform.UIKit.UIWindow)?.isKeyWindow() == true }
        ?.let { (it as platform.UIKit.UIWindow).rootViewController }
        ?: UIApplication.sharedApplication.keyWindow?.rootViewController
        ?: return
    val activityVc = UIActivityViewController(
        activityItems = listOf(fileUrl),
        applicationActivities = null
    )
    presentActivity(activityVc, rootVc)
}

/**
 * Показывает системное «Поделиться» поверх уже открытого (шторки, модалки). На iPad
 * такой контроллер обязан иметь якорь поповера, иначе UIKit бросает исключение.
 */
@OptIn(ExperimentalForeignApi::class)
private fun presentActivity(activityVc: UIActivityViewController, rootVc: platform.UIKit.UIViewController) {
    var top = rootVc
    while (true) top = top.presentedViewController ?: break
    activityVc.popoverPresentationController?.let { popover ->
        popover.sourceView = top.view
        // Якорь – центр экрана без стрелки: подходит и для iPhone, где поповера нет.
        top.view.bounds.useContents {
            popover.sourceRect = platform.CoreGraphics.CGRectMake(
                size.width / 2, size.height / 2, 0.0, 0.0
            )
        }
        popover.permittedArrowDirections = 0uL
    }
    top.presentViewController(activityVc, animated = true, completion = null)
}

actual fun shareLink(text: String, url: String) {
    val scene = UIApplication.sharedApplication.connectedScenes.firstOrNull() as? platform.UIKit.UIWindowScene
    val rootVc = scene?.windows?.firstOrNull { (it as? platform.UIKit.UIWindow)?.isKeyWindow() == true }
        ?.let { (it as platform.UIKit.UIWindow).rootViewController }
        ?: UIApplication.sharedApplication.keyWindow?.rootViewController
        ?: return
    val items = listOfNotNull(text.takeIf { it.isNotBlank() }, NSURL.URLWithString(url) ?: url)
    presentActivity(UIActivityViewController(items, null), rootVc)
}

actual fun copyText(text: String) {
    platform.UIKit.UIPasteboard.generalPasteboard.string = text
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
actual fun millisSinceStart(): Long {
    // Миллисекунды с момента старта процесса: эпоху захватываем в static init
    // (iosLaunchEpochMs) и вычитаем из текущего времени.
    return (Clock.System.now().toEpochMilliseconds() - iosLaunchEpochMs).coerceAtLeast(0)
}

private val iosLaunchEpochMs: Long = Clock.System.now().toEpochMilliseconds()

actual fun networkType(): String = "unknown"

actual fun platformShortName(): String = "ios"

actual fun getPlatformName(): String {
    val device = platform.UIKit.UIDevice.currentDevice
    return "iOS ${device.systemVersion}"
}

@OptIn(ExperimentalForeignApi::class)
actual fun screenMetrics(): String {
    val screen = platform.UIKit.UIScreen.mainScreen
    val size = screen.bounds.useContents { "${size.width.toInt()}x${size.height.toInt()}" }
    return "${size}pt scale=${screen.scale} model=${platform.UIKit.UIDevice.currentDevice.model}"
}

private var iosCrashHandlerInstalled = false

@OptIn(ExperimentalForeignApi::class)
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
            // практически в signal-контексте), очередь в памяти умрёт вместе
            // с процессом. Синхронно пишем файл — уйдёт при следующем запуске.
            runCatching {
                su.spyme.madieasy.di.AppDependencies.analytics
                    .crashRecord(Throwable(msg), screen = "uncaught:NSException")
                    ?.let(::saveCrashRecord)
            }
        }
    )
    // Непойманное исключение Kotlin до NSSetUncaughtExceptionHandler не доходит:
    // Kotlin/Native завершает процесс сам, после этого хука.
    @OptIn(kotlin.experimental.ExperimentalNativeApi::class)
    setUnhandledExceptionHook { error ->
        runCatching {
            su.spyme.madieasy.di.AppDependencies.analytics
                .crashRecord(error, screen = "uncaught:kotlin")
                ?.let(::saveCrashRecord)
        }
    }
}

private fun crashFilePath(): String? {
    val dirs = NSFileManager.defaultManager.URLsForDirectory(NSDocumentDirectory, platform.Foundation.NSUserDomainMask)
    return (dirs.firstOrNull() as? platform.Foundation.NSURL)?.path?.let { "$it/pending-crash.json" }
}

@OptIn(ExperimentalForeignApi::class)
actual fun saveCrashRecord(record: String) {
    val path = crashFilePath() ?: return
    @Suppress("CAST_NEVER_SUCCEEDS")
    (record as platform.Foundation.NSString).writeToFile(path, atomically = true, encoding = platform.Foundation.NSUTF8StringEncoding, error = null)
}

@OptIn(ExperimentalForeignApi::class)
actual fun takeCrashRecord(): String? {
    val path = crashFilePath() ?: return null
    if (!NSFileManager.defaultManager.fileExistsAtPath(path)) return null
    val record = platform.Foundation.NSString.stringWithContentsOfFile(path, platform.Foundation.NSUTF8StringEncoding, null)
    NSFileManager.defaultManager.removeItemAtPath(path, null)
    return record
}

// На iOS статус-бар пока следует системной теме.
actual fun applySystemTheme(dark: Boolean, followSystem: Boolean) {}

actual fun calendarLocale(languageTag: String): androidx.compose.material3.CalendarLocale =
    platform.Foundation.NSLocale(localeIdentifier = languageTag.replace('-', '_'))

// На iOS DatePicker берёт локаль из DatePickerState — подменять нечего.
@androidx.compose.runtime.Composable
actual fun WithCalendarLocale(languageTag: String, content: @androidx.compose.runtime.Composable () -> Unit) = content()
