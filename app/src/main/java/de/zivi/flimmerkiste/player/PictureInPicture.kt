package de.zivi.flimmerkiste.player

import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Rect
import android.graphics.drawable.Icon
import android.os.Build
import android.util.Rational
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import de.zivi.flimmerkiste.R

/**
 * Hält die Angaben für das kleine Fenster (Bild-in-Bild) aktuell und nimmt dessen Knöpfe entgegen.
 *
 * Kann das Gerät kein Bild-in-Bild oder hat es jemand für die App abgeschaltet, passiert einfach nichts.
 */
class PictureInPicture(
    private val activity: ComponentActivity,
    private val onStep: (offsetMs: Long) -> Unit,
    private val onToggle: () -> Unit,
    private val onSkip: () -> Unit,
) {
    val isSupported: Boolean =
        activity.packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)

    /** Ob die Wiedergabe gerade im kleinen Fenster steckt. */
    var isActive by mutableStateOf(false)
        private set

    /** Zählt hoch, kurz bevor das kleine Fenster erscheint. Offene Dialoge schließen sich dann. */
    var departures by mutableIntStateOf(0)
        private set

    private var state = PipState()
    private var bounds: Rect? = null
    private var isClosed = false

    private val rewindAction = activity.packageName + ".kleines_fenster.ZURUECK"
    private val toggleAction = activity.packageName + ".kleines_fenster.UMSCHALTEN"
    private val forwardAction = activity.packageName + ".kleines_fenster.VOR"

    private val skipAction = activity.packageName + ".kleines_fenster.UEBERSPRINGEN"

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                rewindAction -> onStep(-PlayerSession.SEEK_STEP_MS)
                toggleAction -> onToggle()
                forwardAction -> onStep(PlayerSession.SEEK_STEP_MS)
                skipAction -> onSkip()
            }
        }
    }

    fun register() {
        val filter = IntentFilter()
        for (action in listOf(rewindAction, toggleAction, forwardAction, skipAction)) filter.addAction(action)
        ContextCompat.registerReceiver(activity, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    fun unregister() = activity.unregisterReceiver(receiver)

    fun update(newState: PipState) {
        state = newState
        apply()
    }

    /** @param newBounds Bildfläche auf dem Bildschirm. Von dort aus schrumpft das Bild ins kleine Fenster. */
    fun updateBounds(newBounds: Rect) {
        if (isActive || newBounds == bounds) return
        bounds = newBounds
        apply()
    }

    /** Der Player schließt sich. Ab jetzt darf kein kleines Fenster mehr erscheinen. */
    fun close() {
        if (isClosed) return
        state = PipState()
        apply()
        isClosed = true
    }

    /** Jemand verlässt die App. Ab Android 12 öffnet das System das kleine Fenster selbst. */
    fun onUserLeave() {
        if (!isSupported || isClosed || !state.mayEnter) return
        departures++
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) enter()
    }

    /** Liefert false, wenn Android das kleine Fenster nicht zulässt. */
    fun enter(): Boolean {
        if (!isSupported || isClosed) return false
        departures++
        return try {
            activity.enterPictureInPictureMode(parameters())
        } catch (_: IllegalStateException) {
            false
        } catch (_: IllegalArgumentException) {
            false
        }
    }

    fun onModeChanged(active: Boolean) {
        isActive = active
    }

    private fun apply() {
        if (!isSupported || isClosed) return
        try {
            activity.setPictureInPictureParams(parameters())
        } catch (_: IllegalStateException) {
            // Das Gerät lässt es nicht zu. Die Wiedergabe endet dann beim Verlassen wie früher.
        } catch (_: IllegalArgumentException) {
            // Ein Seitenverhältnis, das dieses Gerät nicht annimmt.
        }
    }

    private fun parameters(): PictureInPictureParams {
        val builder = PictureInPictureParams.Builder().setActions(actions())
        state.aspect?.let { builder.setAspectRatio(Rational(it, PipRules.SCALE)) }
        bounds?.let { builder.setSourceRectHint(it) }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            builder.setAutoEnterEnabled(state.mayEnter)
            builder.setSeamlessResizeEnabled(true)
        }
        return builder.build()
    }

    private fun actions(): List<RemoteAction> = listOf(
        action(R.drawable.ic_rewind, R.string.player_rewind, rewindAction),
        if (state.showsPause) {
            action(R.drawable.ic_pause, R.string.player_pause, toggleAction)
        } else {
            action(R.drawable.ic_play, R.string.player_play, toggleAction)
        },
        state.skipLabel?.let { action(R.drawable.ic_next, it, skipAction) }
            ?: action(R.drawable.ic_forward, R.string.player_forward, forwardAction),
    ).take(activity.maxNumPictureInPictureActions)

    private fun action(icon: Int, label: Int, name: String): RemoteAction {
        val text = activity.getString(label)
        val intent = PendingIntent.getBroadcast(
            activity,
            0,
            Intent(name).setPackage(activity.packageName),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return RemoteAction(Icon.createWithResource(activity, icon), text, text, intent)
    }
}
