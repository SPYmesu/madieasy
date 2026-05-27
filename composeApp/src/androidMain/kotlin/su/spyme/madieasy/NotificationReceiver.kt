package su.spyme.madieasy

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat

class NotificationReceiver : BroadcastReceiver() {

    companion object {
        const val CHANNEL_ID = "madieasy_schedule"
        const val EXTRA_TITLE = "notif_title"
        const val EXTRA_BODY = "notif_body"
        const val EXTRA_ID = "notif_id"

        fun createChannel(context: Context) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    "Расписание",
                    NotificationManager.IMPORTANCE_DEFAULT
                ).apply {
                    description = "Уведомления о парах"
                }
                val manager = context.getSystemService(NotificationManager::class.java)
                manager.createNotificationChannel(channel)
            }
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        val title = intent.getStringExtra(EXTRA_TITLE) ?: return
        val body = intent.getStringExtra(EXTRA_BODY) ?: return
        val id = intent.getIntExtra(EXTRA_ID, 0)

        createChannel(context)

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(title)
            .setContentText(body)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setAutoCancel(true)
            .build()

        val manager = context.getSystemService(NotificationManager::class.java)
        manager.notify(id, notification)

        // Телеметрия — действительно ли будильник доставлен AlarmManager, или
        // ОС роняет их после ухода в фон? События `alarm_fired`,
        // посчитанные в Grafana, дают на это ответ. По возможности; к AppDependencies
        // безопасно обращаться из BroadcastReceiver, потому что ленивая инициализация
        // не блокирует дольше одного чтения DataStore.
        runCatching {
            su.spyme.madieasy.di.AppDependencies.analytics.event(
                name = "alarm_fired",
                extra = mapOf(
                    "source" to kotlinx.serialization.json.JsonPrimitive("notification"),
                ),
            )
        }
    }
}
