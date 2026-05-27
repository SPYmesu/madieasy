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

expect fun scheduleNotification(id: Int, title: String, body: String, triggerAtMillis: Long)

expect fun cancelAllNotifications()

/** Short platform tag for analytics labels. Returns `"android"` or `"ios"`. */
expect fun platformShortName(): String

/** Human-readable platform string, e.g. `"Android 14 (SDK 34)"` / `"iOS 17.5"`. */
expect fun getPlatformName(): String

/**
 * Installs a JVM/Native uncaught-exception handler that reports the crash
 * through [su.spyme.madieasy.di.AppDependencies.analytics] before
 * delegating to the platform default (so the OS still surfaces the crash
 * to the user / Play Console). Idempotent.
 */
expect fun installAnalyticsCrashHandler()

/**
 * Returns a short label for the device's current network transport — used
 * as an analytics dimension to tell "MADI is slow" apart from "user is on
 * weak 3G". Values: `wifi` / `cellular` / `none` / `unknown`.
 *
 * Implementation is best-effort; iOS falls back to `unknown` because
 * NWPathMonitor is async-only and we don't keep a live monitor.
 */
expect fun networkType(): String
