package de.zivi.flimmerkiste.player

import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshotFlow
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import de.zivi.flimmerkiste.R
import de.zivi.flimmerkiste.container
import de.zivi.flimmerkiste.ui.FlimmerkisteTheme
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/**
 * Spielt einen Titel im Vollbild oder im kleinen Fenster ab. Bei Serien geht es hier von Folge zu Folge weiter.
 *
 * Es gibt sie nur einmal (`singleTask`). Wer neben dem kleinen Fenster einen anderen Titel startet, bekommt
 * deshalb keinen zweiten Player, sondern [onNewIntent] wechselt den Titel.
 */
class PlayerActivity : ComponentActivity() {
    private val scope = MainScope()
    private lateinit var currentSession: MutableState<PlayerSession>
    private lateinit var pip: PictureInPicture

    private val session: PlayerSession get() = currentSession.value

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(SystemBarStyle.dark(Color.TRANSPARENT), SystemBarStyle.dark(Color.TRANSPARENT))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        currentSession = mutableStateOf(
            createSession(
                fileId = savedInstanceState?.getString(EXTRA_FILE) ?: intent.getStringExtra(EXTRA_FILE).orEmpty(),
                startOver = savedInstanceState == null && intent.getBooleanExtra(EXTRA_START_OVER, false),
            ),
        )
        pip = PictureInPicture(
            activity = this,
            onStep = { session.seekBy(it) },
            onToggle = { session.toggleFromPip() },
            onSkip = { session.skip() },
        )
        pip.register()
        scope.launch {
            combine(snapshotFlow { session.pipState() }, container.settings) { state, settings ->
                state.copy(mayEnter = state.mayEnter && settings?.pipOnLeave == true)
            }.distinctUntilChanged().collect { pip.update(it) }
        }
        setContent {
            FlimmerkisteTheme {
                PlayerScreen(session = session, pip = pip, onPip = ::enterPip, onClose = { finish() })
            }
        }
    }

    private fun createSession(fileId: String, startOver: Boolean) = PlayerSession(
        context = this,
        container = container,
        scope = scope,
        titleId = intent.getStringExtra(EXTRA_TITLE).orEmpty(),
        fileId = fileId,
        startOver = startOver,
    )

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val fileId = intent.getStringExtra(EXTRA_FILE).orEmpty()
        val startOver = intent.getBooleanExtra(EXTRA_START_OVER, false)
        val isSame = session.titleId == intent.getStringExtra(EXTRA_TITLE) && session.currentFileId == fileId
        // Dieselbe Datei läuft ohne Unterbrechung weiter.
        if (isSame && !startOver && session.resume()) return
        session.onStop()
        currentSession.value = createSession(fileId, startOver)
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) session.onStart()
    }

    override fun onStart() {
        super.onStart()
        session.onStart()
    }

    override fun onStop() {
        // Aus dem kleinen Fenster heraus heißt das: weggewischt oder Bildschirm gesperrt.
        session.onStop(staysPaused = isInPictureInPictureMode)
        super.onStop()
    }

    override fun onDestroy() {
        pip.unregister()
        scope.cancel()
        super.onDestroy()
    }

    override fun finish() {
        pip.close()
        super.finish()
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        pip.onUserLeave()
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        pip.onModeChanged(isInPictureInPictureMode)
        // Weggewischt wird das Fenster erst nach onStop verlassen, beim Vergrößern ist die Activity noch gestartet.
        val isStarted = lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        if (!isInPictureInPictureMode && !isStarted) finish()
    }

    private fun enterPip() {
        if (!pip.enter()) Toast.makeText(this, R.string.player_pip_blocked, Toast.LENGTH_LONG).show()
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
