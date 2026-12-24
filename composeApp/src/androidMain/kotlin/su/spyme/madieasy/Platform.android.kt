package su.spyme.madieasy

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import io.ktor.client.*
import io.ktor.client.engine.okhttp.*
import okio.Path.Companion.toPath
import su.spyme.madieasy.data.notification.NotificationPlanner

private lateinit var appContext: Context

fun initAndroid(context: Context) {
    appContext = context.applicationContext
}

actual fun createDataStore(): DataStore<Preferences> {
    return PreferenceDataStoreFactory.createWithPath(
        // Повреждённый файл настроек не должен ронять каждый запуск: начинаем с чистого.
        corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
        produceFile = {
            appContext.filesDir.resolve("madieasy_prefs.preferences_pb").absolutePath.toPath()
        }
    )
}

actual fun requestNotificationPermission() {
    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
        val activity = currentActivity ?: return
        activity.requestPermissions(
            arrayOf(android.Manifest.permission.POST_NOTIFICATIONS),
            1001
        )
    }
}

actual suspend fun notificationsAllowed(): Boolean {
    val nm = androidx.core.app.NotificationManagerCompat.from(appContext)
    // Выключенный канал напоминаний глушит их так же, как общий запрет; ещё не созданный – нет.
    val channel = nm.getNotificationChannelCompat(NotificationReceiver.CHANNEL_ID)
    return nm.areNotificationsEnabled() && channel?.importance != androidx.core.app.NotificationManagerCompat.IMPORTANCE_NONE
}

actual fun openNotificationSettings() {
    val intent = android.content.Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
        putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, appContext.packageName)
        addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    runCatching { appContext.startActivity(intent) }
}

private var currentActivity: android.app.Activity? = null

fun setCurrentActivity(activity: android.app.Activity?) {
    currentActivity = activity
}

actual fun scheduleNotification(id: Int, title: String, body: String, triggerAtMillis: Long) {
    val intent = android.content.Intent(appContext, NotificationReceiver::class.java).apply {
        putExtra(NotificationReceiver.EXTRA_ID, id)
        putExtra(NotificationReceiver.EXTRA_TITLE, title)
        putExtra(NotificationReceiver.EXTRA_BODY, body)
    }
    val pending = android.app.PendingIntent.getBroadcast(
        appContext, id, intent,
        android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE
    )
    val alarm = appContext.getSystemService(Context.ALARM_SERVICE) as android.app.AlarmManager
    val canExact = android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.S ||
        alarm.canScheduleExactAlarms()
    try {
        if (canExact) {
            alarm.setExactAndAllowWhileIdle(android.app.AlarmManager.RTC_WAKEUP, triggerAtMillis, pending)
        } else {
            alarm.setAndAllowWhileIdle(android.app.AlarmManager.RTC_WAKEUP, triggerAtMillis, pending)
        }
    } catch (_: SecurityException) {
        runCatching {
            alarm.setAndAllowWhileIdle(android.app.AlarmManager.RTC_WAKEUP, triggerAtMillis, pending)
        }
    }
}

actual fun cancelAllNotifications() {
    val manager = appContext.getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager
    manager.cancelAll()
    // cancelAll() убирает только показанные; поставленные будильники
    // снимаются отдельно, иначе выключенные напоминания всё равно придут.
    val alarm = appContext.getSystemService(Context.ALARM_SERVICE) as android.app.AlarmManager
    val intent = android.content.Intent(appContext, NotificationReceiver::class.java)
    val base = NotificationPlanner.ID_BASE
    for (id in base until base + NotificationPlanner.MAX_PLANNED) {
        val pending = android.app.PendingIntent.getBroadcast(
            appContext, id, intent,
            android.app.PendingIntent.FLAG_NO_CREATE or android.app.PendingIntent.FLAG_IMMUTABLE
        ) ?: continue
        alarm.cancel(pending)
        pending.cancel()
    }
}

actual fun openUrl(url: String) {
    val intent = android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url))
    intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
    appContext.startActivity(intent)
}

actual fun refreshWidget() {
    su.spyme.madieasy.widget.ScheduleWidget.requestUpdate(appContext)
}

actual fun shareText(text: String, fileName: String) {
    val context = appContext
    val file = java.io.File(context.cacheDir, fileName)
    file.writeText(text)
    val uri = androidx.core.content.FileProvider.getUriForFile(
        context,
        "${context.packageName}.provider",
        file
    )
    val intent = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
        type = "text/calendar"
        putExtra(android.content.Intent.EXTRA_STREAM, uri)
        addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
        addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    context.startActivity(android.content.Intent.createChooser(intent, fileName).apply {
        addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
    })
}

actual fun shareLink(text: String, url: String) {
    val intent = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(android.content.Intent.EXTRA_TEXT, if (text.isBlank()) url else "$text\n$url")
    }
    runCatching {
        appContext.startActivity(android.content.Intent.createChooser(intent, null).apply {
            addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        })
    }
}

actual fun copyText(text: String) {
    val clipboard = appContext.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
    clipboard.setPrimaryClip(android.content.ClipData.newPlainText("MadiEasy", text))
}

actual fun createHttpClient(block: HttpClientConfig<*>.() -> Unit): HttpClient {
    // Своя проверка сертификатов вместо платформенной: она достраивает
    // неполную цепочку МАДИ по caIssuers. Для остальных хостов ведёт себя
    // как системная. Подробности — в MadiTrustManager.kt.
    val trustManager = madiTrustManager(appContext)
    val sslContext = javax.net.ssl.SSLContext.getInstance("TLS").apply {
        init(null, arrayOf<javax.net.ssl.TrustManager>(trustManager), java.security.SecureRandom())
    }
    return HttpClient(OkHttp) {
        engine {
            config {
                sslSocketFactory(sslContext.socketFactory, trustManager)
            }
        }
        block()
    }
}

actual fun millisSinceStart(): Long {
    val start = MadiEasyApp.startMillis
    return if (start > 0) System.currentTimeMillis() - start else 0
}

actual fun networkType(): String = try {
    val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE)
        as? android.net.ConnectivityManager ?: return "unknown"
    val network = cm.activeNetwork ?: return "none"
    val caps = cm.getNetworkCapabilities(network) ?: return "unknown"
    when {
        caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
        caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR) -> "cellular"
        caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET) -> "ethernet"
        else -> "unknown"
    }
} catch (_: SecurityException) {
    // Нет разрешения ACCESS_NETWORK_STATE — пусть аналитика продолжает работать с "unknown",
    // а не роняет всё приложение на первой композиции.
    "unknown"
} catch (_: Throwable) {
    "unknown"
}

actual fun platformShortName(): String = "android"

actual fun getPlatformName(): String =
    "Android ${android.os.Build.VERSION.RELEASE} (SDK ${android.os.Build.VERSION.SDK_INT})"

actual fun screenMetrics(): String {
    val metrics = appContext.resources.displayMetrics
    val fontScale = appContext.resources.configuration.fontScale
    return "${metrics.widthPixels}x${metrics.heightPixels}px " +
        "density=${metrics.density} fontScale=$fontScale " +
        "model=${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}"
}

private val crashFile get() = java.io.File(appContext.filesDir, "pending-crash.json")

actual fun saveCrashRecord(record: String) {
    crashFile.writeText(record)
}

actual fun takeCrashRecord(): String? {
    val file = crashFile
    if (!file.exists()) return null
    return runCatching { file.readText() }.getOrNull().also { file.delete() }
}

@Volatile private var crashHandlerInstalled = false

actual fun installAnalyticsCrashHandler() {
    if (crashHandlerInstalled) return
    crashHandlerInstalled = true
    val previous = Thread.getDefaultUncaughtExceptionHandler()
    Thread.setDefaultUncaughtExceptionHandler { thread, error ->
        // Сеть в умирающем процессе не успевает, а очередь в памяти умирает
        // вместе с ним, поэтому краш пишем в файл, а отправляем при следующем
        // запуске (App.kt). Запись файла — миллисекунды, на ANR не тянет.
        runCatching {
            su.spyme.madieasy.di.AppDependencies.analytics
                .crashRecord(error, screen = "uncaught:${thread.name}")
                ?.let(::saveCrashRecord)
        }
        previous?.uncaughtException(thread, error)
            ?: kotlin.system.exitProcess(1)
    }
}

private var appNightMode: Int? = null

actual fun applySystemTheme(dark: Boolean, followSystem: Boolean) {
    currentActivity?.window?.let { window ->
        androidx.core.view.WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = !dark
            // До Android 10 подложку под кнопками рисует enableEdgeToEdge по
            // системной теме, и значки под неё не трогаем — иначе пропадут.
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                isAppearanceLightNavigationBars = !dark
            }
        }
    }
    appNightMode = when {
        followSystem -> android.app.UiModeManager.MODE_NIGHT_AUTO
        dark -> android.app.UiModeManager.MODE_NIGHT_YES
        else -> android.app.UiModeManager.MODE_NIGHT_NO
    }
    // Тема «как в системе» читает её из конфигурации приложения, а там до
    // записи лежит тема, сохранённая для заставки в прошлый раз.
    if (followSystem) saveAppNightMode()
}

/**
 * Запоминает тему приложения для системной заставки (Android 12+). Зовётся,
 * когда приложение уходит с экрана: на старте тема сначала берётся по
 * умолчанию, а сохранённая приходит следом, и запись сразу дёргала бы
 * конфигурацию дважды на каждом запуске.
 */
fun saveAppNightMode() {
    if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.S) return
    val mode = appNightMode ?: return
    appContext.getSystemService(android.app.UiModeManager::class.java).setApplicationNightMode(mode)
}

actual fun calendarLocale(languageTag: String): androidx.compose.material3.CalendarLocale =
    java.util.Locale.forLanguageTag(languageTag)

@androidx.compose.runtime.Composable
actual fun WithCalendarLocale(languageTag: String, content: @androidx.compose.runtime.Composable () -> Unit) {
    val base = androidx.compose.ui.platform.LocalConfiguration.current
    val localized = androidx.compose.runtime.remember(base, languageTag) {
        android.content.res.Configuration(base).apply { setLocale(java.util.Locale.forLanguageTag(languageTag)) }
    }
    androidx.compose.runtime.CompositionLocalProvider(
        androidx.compose.ui.platform.LocalConfiguration provides localized,
        content = content,
    )
}
