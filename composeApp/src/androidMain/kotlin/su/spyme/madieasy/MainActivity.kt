package su.spyme.madieasy

import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity

class MainActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setCurrentActivity(this)
        setContent {
            App()
        }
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
