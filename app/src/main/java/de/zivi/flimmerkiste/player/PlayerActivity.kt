package de.zivi.flimmerkiste.player

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import de.zivi.flimmerkiste.container
import de.zivi.flimmerkiste.ui.FlimmerkisteTheme
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel

/** Spielt einen Titel im Vollbild ab. Bei Serien geht es hier von Folge zu Folge weiter. */
class PlayerActivity : ComponentActivity() {
    private val scope = MainScope()
    private lateinit var session: PlayerSession

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(SystemBarStyle.dark(Color.TRANSPARENT), SystemBarStyle.dark(Color.TRANSPARENT))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        session = PlayerSession(
            context = this,
            container = container,
            scope = scope,
            titleId = intent.getStringExtra(EXTRA_TITLE).orEmpty(),
            fileId = savedInstanceState?.getString(EXTRA_FILE) ?: intent.getStringExtra(EXTRA_FILE).orEmpty(),
            startOver = savedInstanceState == null && intent.getBooleanExtra(EXTRA_START_OVER, false),
        )
        setContent {
            FlimmerkisteTheme {
                PlayerScreen(session = session, onClose = { finish() })
            }
        }
    }

    override fun onStart() {
        super.onStart()
        session.onStart()
    }

    override fun onStop() {
        session.onStop()
        super.onStop()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(EXTRA_FILE, session.currentFileId)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars()
    }

    private fun hideSystemBars() {
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
    }

    companion object {
        private const val EXTRA_TITLE = "titel"
        private const val EXTRA_FILE = "datei"
        private const val EXTRA_START_OVER = "von_vorn"

        fun start(context: Context, titleId: String, fileId: String, startOver: Boolean = false) {
            context.startActivity(
                Intent(context, PlayerActivity::class.java)
                    .putExtra(EXTRA_TITLE, titleId)
                    .putExtra(EXTRA_FILE, fileId)
                    .putExtra(EXTRA_START_OVER, startOver),
            )
        }
    }
}
