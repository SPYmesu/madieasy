package su.spyme.madieasy

import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import su.spyme.madieasy.ui.navigation.PendingAppLink

class MainActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setCurrentActivity(this)
        // После поворота/восстановления intent тот же – ссылку уже открыли.
        if (savedInstanceState == null) takeAppLink(intent)
        setContent {
            App()
        }
    }

    // launchMode="singleTask": ссылка при открытом приложении приходит сюда.
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        takeAppLink(intent)
    }

    private fun takeAppLink(intent: Intent?) {
        if (intent?.action == Intent.ACTION_VIEW) intent.dataString?.let { PendingAppLink.url.value = it }
    }

    override fun onStop() {
        super.onStop()
        saveAppNightMode()
    }

    override fun onDestroy() {
        super.onDestroy()
        setCurrentActivity(null)
    }
}
