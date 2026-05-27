package su.spyme.madieasy

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import io.ktor.client.*
import io.ktor.client.engine.okhttp.*
import okio.Path.Companion.toPath

private lateinit var appContext: Context

fun initAndroid(context: Context) {
    appContext = context.applicationContext
}

actual fun createDataStore(): DataStore<Preferences> {
    return PreferenceDataStoreFactory.createWithPath(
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

private var currentActivity: android.app.Activity? = null

fun setCurrentActivity(activity: android.app.Activity?) {
    currentActivity = activity
}

actual fun getAppVersion(): String = BuildInfo.VERSION_NAME

actual fun getAppBuildNumber(): String = BuildInfo.BUILD_NUMBER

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

actual fun createHttpClient(block: HttpClientConfig<*>.() -> Unit): HttpClient {
    return HttpClient(OkHttp) {
        block()
    }
}
