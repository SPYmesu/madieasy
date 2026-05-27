package su.spyme.madieasy

import android.app.Application

class MadiEasyApp : Application() {
    override fun onCreate() {
        super.onCreate()
        initAndroid(this)
        NotificationReceiver.createChannel(this)
        // Funnel uncaught Kotlin/JVM exceptions through AnalyticsClient before
        // letting the OS handle the crash. Idempotent — safe to call again.
        installAnalyticsCrashHandler()
    }
}
