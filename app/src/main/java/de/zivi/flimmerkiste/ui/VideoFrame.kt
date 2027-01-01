package de.zivi.flimmerkiste.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import de.zivi.flimmerkiste.container
import de.zivi.flimmerkiste.data.VideoFile
import java.io.File

/** Stand eines Standbildes, das aus der Videodatei selbst kommt. */
sealed interface FrameState {
    data object Loading : FrameState
    data object Missing : FrameState
    data class Ready(val image: File) : FrameState
}

/** Lädt das Standbild, solange das Element zu sehen ist. In Listen sind das nur die sichtbaren Zeilen. */
@Composable
fun rememberVideoFrame(file: VideoFile): FrameState {
    val frames = LocalContext.current.container.frames
    var state by remember(file.progressKey) {
        val known = frames.known(file)
        mutableStateOf<FrameState>(if (known == null) FrameState.Loading else FrameState.Ready(known))
    }
    LaunchedEffect(file.progressKey) {
        val image = frames.load(file)
        state = if (image == null) FrameState.Missing else FrameState.Ready(image)
    }
    return state
}
