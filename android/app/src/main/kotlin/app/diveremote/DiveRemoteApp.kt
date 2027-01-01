package app.diveremote

import android.app.Application
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import kotlinx.coroutines.MainScope

/** One model and one voice for as long as the app runs. */
class DiveRemoteApp : Application() {
    private val scope = MainScope()
    val storage by lazy { Storage(this) }
    val model by lazy { AppModel(storage.load(), ThisPhone(this, storage), storage, scope) }
    val voice by lazy { Voice(this, model, storage, scope) }
}

class MainActivity : ComponentActivity() {
    private val app get() = application as DiveRemoteApp

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(SystemBarStyle.dark(Color.TRANSPARENT), SystemBarStyle.dark(Color.TRANSPARENT))
        // Coming back from the recents list hands over the old link again.
        if (savedInstanceState == null && intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0) open(intent)
        setContent { DiveTheme(app) { RootView() } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        open(intent)
    }

    private fun open(intent: Intent) {
        if (intent.action == Intent.ACTION_VIEW) intent.dataString?.let(app.model::open)
    }
}
