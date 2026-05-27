package su.spyme.madieasy

import android.app.Application

class MadiEasyApp : Application() {

    companion object {
        /**
         * Время самого первого вызова Application.onCreate. App.kt
         * использует его в cold-start LaunchedEffect, чтобы посчитать,
         * сколько прошло от старта процесса до первой композиции.
         */
        @JvmStatic
        var startMillis: Long = 0L
            private set
    }

    override fun onCreate() {
        super.onCreate()
        startMillis = System.currentTimeMillis()
        initAndroid(this)
        NotificationReceiver.createChannel(this)
        // Сначала проводим неперехваченное исключение через
        // AnalyticsClient, потом отдаём управление дефолту ОС — чтобы
        // краш всё равно показался пользователю и попал в Play Console.
        // Idempotent: повторный вызов безопасен.
        installAnalyticsCrashHandler()
    }
}
