package de.zivi.flimmerkiste.ui

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import de.zivi.flimmerkiste.R
import de.zivi.flimmerkiste.data.Progress
import de.zivi.flimmerkiste.data.TitleView
import de.zivi.flimmerkiste.data.VideoFile
import de.zivi.flimmerkiste.data.WatchLogic

val CardShape = RoundedCornerShape(10.dp)

/** Tablets und breite Fenster bekommen mehr Rand und größere Kacheln. */
@Composable
fun isWideScreen(): Boolean = LocalConfiguration.current.screenWidthDp >= 600

@Composable
fun screenPadding(): Dp = if (isWideScreen()) 32.dp else 16.dp

@Composable
fun posterWidth(): Dp = if (isWideScreen()) 150.dp else 116.dp

/** Ein ruhiger Farbverlauf, der zu jedem Titel immer gleich aussieht. */
private fun tileBrush(name: String): Brush {
    val hue = Math.floorMod(name.hashCode(), 360).toFloat()
    return Brush.linearGradient(
        listOf(
            Color.hsl(hue, 0.38f, 0.30f),
            Color.hsl((hue + 35f) % 360f, 0.42f, 0.13f),
        ),
    )
}

/**
 * Bild eines Titels. Fehlt es, erscheint die Kachel aus Farbverlauf und Name.
 *
 * @param frameOf Videodatei, aus der ein Standbild kommt, wenn es [imageUrl] nicht gibt
 * @param fallbackUrl Bild für den Fall, dass auch das Standbild fehlt
 * @param nameOnFrame schreibt den Namen lesbar über das Standbild
 */
@Composable
fun Artwork(
    name: String,
    imageUrl: String?,
    modifier: Modifier = Modifier,
    showName: Boolean = true,
    frameOf: VideoFile? = null,
    fallbackUrl: String? = null,
    nameOnFrame: Boolean = false,
) {
    val frame = if (imageUrl == null && frameOf != null) rememberVideoFrame(frameOf) else FrameState.Missing
    val model: Any? = imageUrl ?: when (frame) {
        is FrameState.Ready -> frame.image
        FrameState.Missing -> fallbackUrl
        FrameState.Loading -> null
    }
    Box(modifier.background(tileBrush(name)).clearAndSetSemantics { }) {
        if (showName) {
            Text(
                text = name,
                modifier = Modifier.align(Alignment.Center).padding(10.dp),
                color = Color.White.copy(alpha = 0.92f),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center,
                maxLines = 5,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (model != null) {
            AsyncImage(
                model = model,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
            )
        }
        if (nameOnFrame && frame is FrameState.Ready) {
            Text(
                text = name,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.85f))))
                    .padding(start = 8.dp, end = 8.dp, top = 28.dp, bottom = 8.dp),
                color = Color.White,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center,
                maxLines = 4,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
fun PosterCard(view: TitleView, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val description = listOfNotNull(view.name, view.year?.toString()).joinToString(", ")
    Artwork(
        name = view.name,
        imageUrl = view.posterUrl,
        modifier = modifier
            .semantics { contentDescription = description }
            .clip(CardShape)
            .clickable(onClick = onClick)
            .aspectRatio(2f / 3f),
        // Nur bei Filmen. Serien haben hier keine einzelne Datei.
        frameOf = view.title.movieFiles.firstOrNull(),
        nameOnFrame = true,
    )
}

/** Beschriftung des Knopfes zum Fortfahren. */
@Composable
fun resumeLabel(target: WatchLogic.Target, isStarted: Boolean): String {
    val resources = LocalContext.current.resources
    val code = target.episode?.let { episodeCode(resources, it) }
    return when {
        code == null -> stringResource(R.string.resume)
        isStarted -> stringResource(R.string.resume_episode, code)
        else -> stringResource(R.string.next_episode, code)
    }
}

/** Fortschrittsbalken und Restzeit. Ohne bekannte Dauer gibt es nichts zu zeigen. */
@Composable
fun ResumeProgress(progress: Progress) {
    if (!progress.isStarted || progress.durationMs <= 0) return
    val resources = LocalContext.current.resources
    val minutes = ((progress.durationMs - progress.positionMs) / 60_000).toInt().coerceAtLeast(1)
    ProgressLine(progress.fraction ?: 0f, Modifier.widthIn(max = 420.dp))
    Text(
        text = stringResource(R.string.minutes_left, formatRuntime(resources, minutes)),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.bodySmall,
    )
}

@Composable
fun ProgressLine(fraction: Float, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().height(3.dp).background(Color.White.copy(alpha = 0.25f))) {
        Box(
            Modifier
                .fillMaxWidth(fraction.coerceIn(0f, 1f))
                .fillMaxHeight()
                .background(MaterialTheme.colorScheme.primary),
        )
    }
}

@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        modifier = modifier.semantics { heading() },
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.SemiBold,
    )
}

@Composable
fun SymbolButton(
    @DrawableRes icon: Int,
    @StringRes label: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    IconButton(onClick = onClick, modifier = modifier) {
        Icon(painterResource(icon), contentDescription = stringResource(label))
    }
}

/** Kopfzeile für Unterseiten. */
@Composable
fun ScreenHeader(title: String, onBack: (() -> Unit)?, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier.fillMaxWidth().padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (onBack != null) {
            SymbolButton(R.drawable.ic_back, R.string.back, onBack, Modifier.padding(start = 4.dp))
        }
        Text(
            text = title,
            modifier = Modifier
                .padding(horizontal = if (onBack == null) screenPadding() else 8.dp)
                .semantics { heading() },
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

@Composable
fun CenterMessage(title: String?, text: String, modifier: Modifier = Modifier, action: @Composable () -> Unit = {}) {
    Column(
        modifier = modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (title != null) {
            Text(title, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
        }
        Text(
            text = text,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        action()
    }
}

@Composable
fun Loading(text: String, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        CircularProgressIndicator()
        Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
    }
}
