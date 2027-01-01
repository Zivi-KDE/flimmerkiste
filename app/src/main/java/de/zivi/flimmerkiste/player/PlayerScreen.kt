package de.zivi.flimmerkiste.player

import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.Rect
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.ui.PlayerView
import de.zivi.flimmerkiste.R
import de.zivi.flimmerkiste.skip.SkipKind
import de.zivi.flimmerkiste.skip.SkipRules
import de.zivi.flimmerkiste.skip.SkipSource
import de.zivi.flimmerkiste.ui.CardShape
import de.zivi.flimmerkiste.ui.SymbolButton
import de.zivi.flimmerkiste.ui.formatTime
import kotlinx.coroutines.delay

private const val HIDE_AFTER_MS = 4_000L
private const val HINT_MS = 700L
private const val FACTS_REFRESH_MS = 1_000L

@Composable
fun PlayerScreen(session: PlayerSession, pip: PictureInPicture, onPip: () -> Unit, onClose: () -> Unit) {
    var showControls by remember { mutableStateOf(true) }
    var showTracks by remember { mutableStateOf(false) }
    // Zählt Berührungen, damit die Bedienung danach wieder die volle Zeit sichtbar bleibt.
    var touches by remember { mutableIntStateOf(0) }
    // Auch ein Finger, der auf dem Regler stillhält, lässt die Bedienung stehen.
    var isDragging by remember { mutableStateOf(false) }
    var hint by remember { mutableStateOf<Int?>(null) }
    val accessibility = LocalAccessibilityManager.current
    val isWaiting = session.countdown != null || session.problem != null

    val step: (Boolean) -> Unit = { forward ->
        session.seekBy(if (forward) PlayerSession.SEEK_STEP_MS else -PlayerSession.SEEK_STEP_MS)
        touches++
    }

    LaunchedEffect(session.isFinished) { if (session.isFinished) onClose() }
    LaunchedEffect(pip.departures, pip.isActive) { showTracks = false }
    // Steht die Wiedergabe, etwa am Ende einer Folge, bleibt die Bedienung sichtbar.
    LaunchedEffect(session.isPlaying, session.isBuffering) {
        if (!session.isPlaying && !session.isBuffering) showControls = true
    }
    LaunchedEffect(showControls, showTracks, session.isPlaying, touches, isDragging) {
        if (showControls && !showTracks && !isDragging && session.isPlaying) {
            val timeout = accessibility?.calculateRecommendedTimeoutMillis(
                originalTimeoutMillis = HIDE_AFTER_MS,
                containsIcons = true,
                containsText = true,
                containsControls = true,
            ) ?: HIDE_AFTER_MS
            delay(timeout)
            showControls = false
        }
    }
    LaunchedEffect(hint, touches) {
        if (hint != null) {
            delay(HINT_MS)
            hint = null
        }
    }
    val brightness = rememberPlayerBrightness(isActive = !pip.isActive)
    KeepScreenOn(session.isPlaying || session.isBuffering || session.countdown != null)

    Surface(Modifier.fillMaxSize(), color = Color.Black, contentColor = Color.White) {
        Box(Modifier.fillMaxSize()) {
            AndroidView(
                factory = { context ->
                    PlayerView(context).apply {
                        useController = false
                        // Tippen übernimmt die Compose-Ebene darüber.
                        isClickable = false
                        isFocusable = false
                        // Diese Fläche zeigt nur das Bild, ohne schwarze Ränder.
                        videoSurfaceView?.addOnLayoutChangeListener { view, _, _, _, _, _, _, _, _ ->
                            val bounds = Rect()
                            if (view.getGlobalVisibleRect(bounds)) pip.updateBounds(bounds)
                        }
                    }
                },
                modifier = Modifier.fillMaxSize(),
                onRelease = { it.player = null },
                update = { it.player = session.player },
            )
            // Im kleinen Fenster ist nur das Bild zu sehen. Die Knöpfe dort kommen von Android.
            if (!pip.isActive) {
                TapLayer(
                    onTap = {
                        showControls = !showControls
                        touches++
                    },
                    onDoubleTap = { forward ->
                        hint = if (forward) R.string.player_hint_forward else R.string.player_hint_rewind
                        step(forward)
                    },
                )
                hint?.let { text ->
                    Text(
                        text = stringResource(text),
                        modifier = Modifier
                            .align(
                                if (text == R.string.player_hint_forward) {
                                    Alignment.CenterEnd
                                } else {
                                    Alignment.CenterStart
                                },
                            )
                            .safeDrawingPadding()
                            .padding(horizontal = 72.dp)
                            .background(Color.Black.copy(alpha = 0.55f), CardShape)
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        style = MaterialTheme.typography.titleMedium,
                    )
                }
                if (session.isBuffering && session.problem == null) {
                    CircularProgressIndicator(Modifier.align(Alignment.Center).size(72.dp))
                }
                AnimatedVisibility(
                    visible = showControls && !isWaiting,
                    enter = fadeIn(),
                    exit = fadeOut(),
                ) {
                    Controls(
                        session = session,
                        brightness = brightness,
                        onClose = onClose,
                        onStep = step,
                        onTouch = { touches++ },
                        onDragging = { isDragging = it },
                        onTracks = { showTracks = true },
                        onPip = onPip.takeIf { pip.isSupported },
                    )
                }
                session.notice?.let { text ->
                    Text(
                        text = stringResource(text),
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .safeDrawingPadding()
                            .padding(top = 72.dp, start = 24.dp, end = 24.dp)
                            .background(Color.Black.copy(alpha = 0.7f), CardShape)
                            .padding(horizontal = 16.dp, vertical = 10.dp)
                            .semantics { liveRegion = LiveRegionMode.Polite },
                        textAlign = TextAlign.Center,
                    )
                }
                SkipButton(session, showControls, isWaiting) { touches++ }
                CountdownCard(session, onClose)
                ProblemCard(session, onClose)
            }
        }
    }
    if (showTracks && !pip.isActive) TracksDialog(session, onDismiss = { showTracks = false })
}

@Composable
private fun KeepScreenOn(enabled: Boolean) {
    val view = LocalView.current
    DisposableEffect(view, enabled) {
        view.keepScreenOn = enabled
        onDispose { view.keepScreenOn = false }
    }
}

@Composable
private fun TapLayer(onTap: () -> Unit, onDoubleTap: (forward: Boolean) -> Unit) {
    val surfaceLabel = stringResource(R.string.player_surface)
    val toggleLabel = stringResource(R.string.player_toggle_controls)
    Box(
        Modifier
            .fillMaxSize()
            .semantics {
                contentDescription = surfaceLabel
                onClick(label = toggleLabel) {
                    onTap()
                    true
                }
            }
            .pointerInput(Unit) {
                detectTapGestures(
                    onDoubleTap = { offset -> onDoubleTap(offset.x > size.width / 2f) },
                    onTap = { onTap() },
                )
            },
    )
}

@Composable
private fun Controls(
    session: PlayerSession,
    brightness: PlayerBrightness,
    onClose: () -> Unit,
    onStep: (forward: Boolean) -> Unit,
    onTouch: () -> Unit,
    onDragging: (Boolean) -> Unit,
    onTracks: () -> Unit,
    /** null, wenn das Gerät kein kleines Fenster kann. */
    onPip: (() -> Unit)?,
) {
    val shade = Color.Black
    Box(Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .background(Brush.verticalGradient(listOf(shade.copy(alpha = 0.75f), Color.Transparent)))
                .safeDrawingPadding()
                .padding(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SymbolButton(R.drawable.ic_back, R.string.back, onClose)
            Column(Modifier.weight(1f).padding(horizontal = 8.dp)) {
                Text(
                    text = session.heading,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (session.subheading.isNotEmpty()) {
                    Text(
                        text = session.subheading,
                        color = Color.White.copy(alpha = 0.75f),
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (onPip != null) SymbolButton(R.drawable.ic_pip, R.string.player_pip, onPip)
            SymbolButton(R.drawable.ic_tracks, R.string.player_tracks, onTracks)
            if (session.next != null) {
                SymbolButton(R.drawable.ic_next, R.string.player_next, onClick = { session.playNext() })
            }
        }
        Row(
            modifier = Modifier.align(Alignment.Center),
            horizontalArrangement = Arrangement.spacedBy(36.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            StepButton(R.drawable.ic_rewind, R.string.player_rewind, onClick = { onStep(false) })
            if (session.isBuffering) {
                // Hier dreht sich gerade die Ladeanzeige.
                Spacer(Modifier.size(80.dp))
            } else {
                IconButton(
                    onClick = {
                        session.togglePlay()
                        onTouch()
                    },
                    modifier = Modifier.size(80.dp),
                ) {
                    Icon(
                        // Bei einem Anruf ruht die Wiedergabe nur. Ein Tipp hält sie dann an, also steht hier Pause.
                        painterResource(if (session.willPlay) R.drawable.ic_pause else R.drawable.ic_play),
                        contentDescription = stringResource(
                            if (session.willPlay) R.string.player_pause else R.string.player_play,
                        ),
                        modifier = Modifier.size(60.dp),
                    )
                }
            }
            StepButton(R.drawable.ic_forward, R.string.player_forward, onClick = { onStep(true) })
        }
        BrightnessBar(
            brightness = brightness,
            onTouch = onTouch,
            onDragging = onDragging,
            modifier = Modifier.align(Alignment.CenterStart).safeDrawingPadding().padding(start = 8.dp),
        )
        Timeline(session, onTouch, onDragging)
    }
}

@Composable
private fun StepButton(icon: Int, label: Int, onClick: () -> Unit) {
    IconButton(onClick = onClick, modifier = Modifier.size(64.dp)) {
        Box(contentAlignment = Alignment.Center) {
            Icon(painterResource(icon), contentDescription = stringResource(label), modifier = Modifier.size(46.dp))
            Text(
                text = stringResource(R.string.player_step),
                modifier = Modifier.clearAndSetSemantics { },
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
            )
        }
    }
}

@Composable
private fun BoxScope.Timeline(session: PlayerSession, onTouch: () -> Unit, onDragging: (Boolean) -> Unit) {
    // Verschwindet der Regler mitten im Ziehen, etwa am Ende der Folge, kommt das Loslassen hier nicht mehr an.
    DisposableEffect(Unit) { onDispose { onDragging(false) } }
    // Während des Ziehens zählt der Finger, nicht die laufende Wiedergabe.
    var dragged by remember { mutableStateOf<Float?>(null) }
    val duration = session.durationMs
    // Ohne Dauer lässt sich die Stelle nicht einordnen. Dann steht hier nur die laufende Zeit.
    val isKnown = duration > 0
    val shown = dragged?.takeIf { isKnown }?.toLong() ?: session.positionMs
    val label = stringResource(R.string.player_timeline)
    val time = stringResource(R.string.player_time, formatTime(shown), formatTime(duration))

    Row(
        modifier = Modifier
            .align(Alignment.BottomCenter)
            .fillMaxWidth()
            .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.8f))))
            .safeDrawingPadding()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(formatTime(shown), style = MaterialTheme.typography.bodyMedium)
        if (isKnown) {
            Slider(
                value = shown.coerceIn(0L, duration).toFloat(),
                onValueChange = {
                    dragged = it
                    onDragging(true)
                    onTouch()
                },
                modifier = Modifier
                    .weight(1f)
                    .semantics {
                        contentDescription = label
                        stateDescription = time
                    },
                valueRange = 0f..duration.toFloat(),
                onValueChangeFinished = {
                    dragged?.let { session.seekTo(it.toLong()) }
                    dragged = null
                    onDragging(false)
                },
            )
            Text(formatTime(duration), style = MaterialTheme.typography.bodyMedium)
        }
    }
}

/** Steht ein paar Sekunden von selbst da. Danach erscheint der Knopf zusammen mit der übrigen Bedienung. */
@Composable
private fun BoxScope.SkipButton(session: PlayerSession, showControls: Boolean, isWaiting: Boolean, onTouch: () -> Unit) {
    val segment = session.skipNow
    val accessibility = LocalAccessibilityManager.current
    var isFresh by remember(segment?.kind, segment?.source) { mutableStateOf(true) }
    LaunchedEffect(segment?.kind, segment?.source) {
        if (segment == null) return@LaunchedEffect
        delay(
            accessibility?.calculateRecommendedTimeoutMillis(
                originalTimeoutMillis = SkipRules.SHOWN_MS,
                containsText = true,
                containsControls = true,
            ) ?: SkipRules.SHOWN_MS,
        )
        isFresh = false
    }
    if (segment == null || isWaiting || !(isFresh || showControls)) return
    Button(
        onClick = {
            session.skip()
            onTouch()
        },
        modifier = Modifier
            .align(Alignment.BottomEnd)
            .safeDrawingPadding()
            // Über der Zeitleiste, damit sich beide nie überdecken.
            .padding(end = 24.dp, bottom = 72.dp)
            .heightIn(min = 52.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
        shape = CardShape,
    ) {
        Text(stringResource(session.skipLabel(segment)), style = MaterialTheme.typography.titleMedium)
    }
}

@Composable
private fun BoxScope.CountdownCard(session: PlayerSession, onClose: () -> Unit) {
    val seconds = session.countdown ?: return
    val next = session.next ?: return
    Column(
        modifier = Modifier
            .align(Alignment.BottomEnd)
            .safeDrawingPadding()
            .padding(24.dp)
            .widthIn(max = 420.dp)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh, CardShape)
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = pluralStringResource(R.plurals.player_countdown, seconds, seconds),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(session.describe(next), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(onClick = { session.playNext() }) { Text(stringResource(R.string.player_next_now)) }
            OutlinedButton(onClick = { session.cancelCountdown() }) { Text(stringResource(R.string.cancel)) }
            TextButton(onClick = onClose) { Text(stringResource(R.string.close)) }
        }
    }
}

@Composable
private fun BoxScope.ProblemCard(session: PlayerSession, onClose: () -> Unit) {
    val problem = session.problem ?: return
    Column(
        modifier = Modifier
            .align(Alignment.Center)
            .padding(24.dp)
            .widthIn(max = 520.dp)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh, CardShape)
            .padding(24.dp)
            .semantics { liveRegion = LiveRegionMode.Assertive },
        verticalArrangement = Arrangement.spacedBy(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(problem.title, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
        Text(problem.text, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (problem.canContinue) {
                OutlinedButton(onClick = { session.continueDespiteProblem() }) {
                    Text(stringResource(R.string.problem_continue))
                }
            }
            Button(onClick = onClose) { Text(stringResource(R.string.back)) }
        }
    }
}

@Composable
private fun TracksDialog(session: PlayerSession, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) } },
        title = { Text(stringResource(R.string.player_tracks)) },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                TrackHeading(stringResource(R.string.tracks_audio))
                if (session.audioTracks.isEmpty()) Text(stringResource(R.string.tracks_none))
                session.audioTracks.forEach { track ->
                    TrackRow(track.label, track.selected, track.supported) { session.selectAudio(track) }
                }
                TrackHeading(stringResource(R.string.tracks_text))
                if (session.textTracks.isEmpty()) {
                    Text(stringResource(R.string.tracks_none))
                } else {
                    TrackRow(
                        label = stringResource(R.string.tracks_off),
                        selected = session.textTracks.none { it.selected },
                        supported = true,
                    ) { session.selectText(null) }
                    session.textTracks.forEach { track ->
                        TrackRow(track.label, track.selected, track.supported) { session.selectText(track) }
                    }
                }
                SkipSection(session)
                TechnicalDetails(session)
            }
        },
    )
}

/** Zeigt, was die App gefunden hat, und lässt es von Hand berichtigen. */
@Composable
private fun SkipSection(session: PlayerSession) {
    TrackHeading(stringResource(R.string.skip_heading))
    Text(stringResource(R.string.skip_help), style = MaterialTheme.typography.bodySmall)
    for (kind in SkipKind.entries) {
        val segment = session.skips.firstOrNull { it.kind == kind }
        val mark = session.skipMarks[kind]
        // Eine Vorschau kennt die App nur aus Kapiteln. Sonst wäre die Zeile immer leer.
        if (kind == SkipKind.PREVIEW && segment == null && mark == null) continue
        val name = stringResource(
            when (kind) {
                SkipKind.INTRO -> R.string.skip_kind_intro
                SkipKind.RECAP -> R.string.skip_kind_recap
                SkipKind.CREDITS -> R.string.skip_kind_credits
                SkipKind.PREVIEW -> R.string.skip_kind_preview
            },
        )
        val start = mark?.startMs
        Text(
            text = when {
                mark?.off == true -> stringResource(R.string.skip_off, name)
                start != null && mark.endMs == null -> stringResource(R.string.skip_open_end, name, formatTime(start))
                segment == null -> stringResource(R.string.skip_missing, name)
                else -> stringResource(
                    R.string.skip_range,
                    name,
                    formatTime(segment.startMs),
                    formatTime(segment.endMs),
                    stringResource(
                        when (segment.source) {
                            SkipSource.HAND -> R.string.skip_from_hand
                            SkipSource.CHAPTER -> R.string.skip_from_chapter
                            SkipSource.SOUND, SkipSource.PICTURE -> R.string.skip_from_sound
                        },
                    ),
                )
            },
            modifier = Modifier.padding(top = 10.dp),
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TextButton(onClick = { session.markSkip(kind, isStart = true) }) { Text(stringResource(R.string.skip_set_start)) }
            TextButton(onClick = { session.markSkip(kind, isStart = false) }) { Text(stringResource(R.string.skip_set_end)) }
            if (mark != null) {
                TextButton(onClick = { session.resetSkip(kind) }) { Text(stringResource(R.string.skip_reset)) }
            } else if (segment != null) {
                TextButton(onClick = { session.removeSkip(kind) }) { Text(stringResource(R.string.skip_remove)) }
            }
        }
    }
}

/** Angaben für die Fehlersuche. Sie bleiben auf dem Gerät, bis jemand sie selbst kopiert und weitergibt. */
@Composable
private fun TechnicalDetails(session: PlayerSession) {
    val context = LocalContext.current
    val label = stringResource(R.string.tech_title)
    var isCopied by remember { mutableStateOf(false) }
    val lines by produceState(emptyList<String>(), session) {
        while (true) {
            session.loadFacts()
            value = session.technicalLines()
            delay(FACTS_REFRESH_MS)
        }
    }

    TrackHeading(label)
    lines.forEach { Text(it, Modifier.padding(vertical = 2.dp), style = MaterialTheme.typography.bodySmall) }
    OutlinedButton(
        onClick = {
            val clip = ClipData.newPlainText(label, lines.joinToString("\n"))
            context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(clip)
            isCopied = true
        },
        modifier = Modifier.padding(top = 8.dp),
    ) {
        Text(stringResource(if (isCopied) R.string.tech_copied else R.string.tech_copy))
    }
}

@Composable
private fun TrackHeading(text: String) {
    Text(
        text = text,
        modifier = Modifier.padding(top = 12.dp, bottom = 4.dp),
        color = MaterialTheme.colorScheme.primary,
        style = MaterialTheme.typography.titleSmall,
    )
}

@Composable
private fun TrackRow(label: String, selected: Boolean, supported: Boolean, onSelect: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .selectable(selected = selected, enabled = supported, role = Role.RadioButton, onClick = onSelect)
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null, enabled = supported)
        Spacer(Modifier.width(12.dp))
        Text(if (supported) label else stringResource(R.string.track_unsupported, label))
    }
}
