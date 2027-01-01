package de.zivi.flimmerkiste.player

import android.provider.Settings
import android.view.Window
import android.view.WindowManager
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import de.zivi.flimmerkiste.R
import kotlin.math.roundToInt

/**
 * Helligkeit im Player. Sie gilt nur für dieses Fenster und braucht keine Berechtigung. Verlässt man den Player,
 * zählt wieder die Einstellung des Handys.
 */
class PlayerBrightness(private val chosen: MutableState<Float?>, private val systemLevel: () -> Float) {
    /** Was jemand hier eingestellt hat, sonst null. */
    val chosenLevel: Float? get() = chosen.value

    val level: Float get() = chosen.value ?: systemLevel()

    fun set(level: Float) {
        chosen.value = level.coerceIn(0f, 1f)
    }
}

/** @param isActive false im kleinen Fenster, denn sonst bliebe das ganze Handy so hell oder dunkel */
@Composable
fun rememberPlayerBrightness(isActive: Boolean): PlayerBrightness {
    val window = LocalActivity.current?.window
    val resolver = LocalContext.current.contentResolver
    val chosen = rememberSaveable { mutableStateOf<Float?>(null) }
    val brightness = remember(chosen, resolver) {
        PlayerBrightness(chosen) {
            BrightnessRules.levelOfSetting(Settings.System.getInt(resolver, Settings.System.SCREEN_BRIGHTNESS, 128))
        }
    }
    val wanted = brightness.chosenLevel?.takeIf { isActive }
    LaunchedEffect(window, wanted) { window?.applyBrightness(wanted) }
    return brightness
}

private fun Window.applyBrightness(level: Float?) {
    attributes = attributes.apply {
        screenBrightness =
            if (level == null) WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE else BrightnessRules.toScreen(level)
    }
}

/** Senkrechter Regler am linken Rand. Wie weit der Finger wandert, zählt, nicht wo er aufsetzt. So springt nichts. */
@Composable
fun BrightnessBar(
    brightness: PlayerBrightness,
    onTouch: () -> Unit,
    onDragging: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    // Verschwindet der Regler mitten im Ziehen, kommt das Loslassen hier nicht mehr an.
    DisposableEffect(Unit) { onDispose { onDragging(false) } }
    val level = brightness.level
    val label = stringResource(R.string.player_brightness)
    val percent = stringResource(R.string.player_brightness_value, (level * 100).roundToInt())
    val filled = MaterialTheme.colorScheme.primary

    Column(
        modifier = modifier
            .width(56.dp)
            .pointerInput(brightness) {
                detectVerticalDragGestures(
                    onDragStart = { onDragging(true) },
                    onDragEnd = { onDragging(false) },
                    onDragCancel = { onDragging(false) },
                ) { change, amount ->
                    change.consume()
                    brightness.set(brightness.level - amount / BAR_HEIGHT.toPx())
                    onTouch()
                }
            }
            .semantics(mergeDescendants = true) {
                contentDescription = label
                stateDescription = percent
                progressBarRangeInfo = ProgressBarRangeInfo(level, 0f..1f)
                setProgress { target ->
                    brightness.set(target)
                    onTouch()
                    true
                }
            }
            .padding(vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(
            Modifier
                .width(6.dp)
                .height(BAR_HEIGHT)
                .drawBehind {
                    val corner = CornerRadius(size.width / 2f)
                    drawRoundRect(Color.White.copy(alpha = 0.35f), cornerRadius = corner)
                    // Auch ganz unten bleibt ein Punkt stehen, damit der Regler als solcher zu erkennen ist.
                    val height = (size.height * level).coerceAtLeast(size.width)
                    drawRoundRect(
                        color = filled,
                        topLeft = Offset(0f, size.height - height),
                        size = Size(size.width, height),
                        cornerRadius = corner,
                    )
                },
        )
        Icon(painterResource(R.drawable.ic_brightness), contentDescription = null, modifier = Modifier.size(24.dp))
    }
}

private val BAR_HEIGHT = 140.dp
