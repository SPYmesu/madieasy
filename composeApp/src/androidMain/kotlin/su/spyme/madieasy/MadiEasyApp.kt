package su.spyme.madieasy

import android.app.Application

class MadiEasyApp : Application() {
    override fun onCreate() {
        super.onCreate()
        initAndroid(this)
        NotificationReceiver.createChannel(this)
    }
}
