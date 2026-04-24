package su.spyme.madieasy

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import io.ktor.client.*

expect fun createDataStore(): DataStore<Preferences>

expect fun createHttpClient(block: HttpClientConfig<*>.() -> Unit): HttpClient

expect fun shareText(text: String, fileName: String)

expect fun requestNotificationPermission()

expect fun refreshWidget()

expect fun openUrl(url: String)

expect fun getAppVersion(): String
expect fun getAppBuildNumber(): String

expect fun isNetworkAvailable(): Boolean

expect fun scheduleNotification(id: Int, title: String, body: String, triggerAtMillis: Long)

expect fun cancelAllNotifications()
