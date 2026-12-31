package de.zivi.flimmerkiste.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import de.zivi.flimmerkiste.AppContainer
import de.zivi.flimmerkiste.R
import de.zivi.flimmerkiste.data.Episode
import de.zivi.flimmerkiste.data.Progress
import de.zivi.flimmerkiste.data.TitleKind
import de.zivi.flimmerkiste.data.TitleView
import de.zivi.flimmerkiste.data.TmdbImages
import de.zivi.flimmerkiste.data.VideoFile
import de.zivi.flimmerkiste.data.WatchLogic
import kotlinx.coroutines.launch

@Composable
fun DetailScreen(
    container: AppContainer,
    titleId: String,
    onBack: () -> Unit,
    openMatch: () -> Unit,
    play: (titleId: String, fileId: String, startOver: Boolean) -> Unit,
) {
    val views by container.views.collectAsState()
    val entries by container.progress.entries.collectAsState()
    val view = remember(views, titleId) { views?.firstOrNull { it.id == titleId } }
    val progress = entries

    Box(Modifier.fillMaxSize()) {
        when {
            views == null || progress == null -> Loading(stringResource(R.string.loading))
            view == null -> CenterMessage(title = null, text = stringResource(R.string.title_gone))
            else -> DetailContent(
                view = view,
                progress = progress,
                openMatch = openMatch,
                onPlay = { file, startOver -> play(view.id, file.id, startOver) },
                onWatched = { files, watched ->
                    container.scope.launch { container.progress.setWatched(files, watched) }
                },
            )
        }
        Box(
            Modifier
                .statusBarsPadding()
                .padding(8.dp)
                .clip(CircleShape)
                .background(Color.Black.copy(alpha = 0.45f)),
        ) {
            SymbolButton(R.drawable.ic_back, R.string.back, onBack)
        }
    }
}

@Composable
private fun DetailContent(
    view: TitleView,
    progress: Map<String, Progress>,
    openMatch: () -> Unit,
    onPlay: (VideoFile, Boolean) -> Unit,
    onWatched: (List<VideoFile>, Boolean) -> Unit,
) {
    val title = view.title
    val target = remember(title, progress) { WatchLogic.playTarget(title, progress) }
    val seasons = remember(title) { title.episodes.map { it.season }.distinct() }
    var chosenSeason by rememberSaveable(view.id) { mutableStateOf<Int?>(null) }
    val season = chosenSeason?.takeIf { it in seasons } ?: target?.episode?.season ?: seasons.firstOrNull()
    val episodes = remember(title, season) { title.episodes.filter { it.season == season } }
    val bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = bottom + 24.dp)) {
        item(key = "kopf") { Header(view) }
        item(key = "knoepfe") {
            Actions(view, target, progress, openMatch, onPlay, onWatched)
        }
        if (view.kind == TitleKind.SERIES) {
            item(key = "staffeln") {
                SeasonPicker(
                    seasons = seasons,
                    selected = season,
                    onSelect = { chosenSeason = it },
                    isWatched = episodes.all { progress[it.file.progressKey]?.watched == true },
                    onWatched = { watched -> onWatched(episodes.map { it.file }, watched) },
                )
            }
            items(episodes, key = { it.file.id }) { episode ->
                EpisodeRow(
                    view = view,
                    episode = episode,
                    progress = progress[episode.file.progressKey],
                    onPlay = { onPlay(episode.file, false) },
                    onWatched = { watched -> onWatched(listOf(episode.file), watched) },
                )
            }
        } else if (title.movieFiles.size > 1) {
            item(key = "dateien") {
                SectionTitle(
                    stringResource(R.string.files_title),
                    Modifier.padding(start = screenPadding(), top = 20.dp, bottom = 4.dp),
                )
            }
            items(title.movieFiles, key = { it.id }) { file ->
                FileRow(file, progress[file.progressKey], onPlay = { onPlay(file, false) })
            }
        }
    }
}

@Composable
private fun Header(view: TitleView) {
    val background = MaterialTheme.colorScheme.background
    val resources = LocalContext.current.resources
    val height = (LocalConfiguration.current.screenHeightDp * 0.5f).coerceIn(240f, 520f).dp
    val facts = listOfNotNull(
        view.year?.toString(),
        view.metadata?.runtimeMinutes?.let { formatRuntime(resources, it) },
    ) + view.genres

    Column {
        Box(Modifier.fillMaxWidth().height(height)) {
            Artwork(view.name, view.backdropUrl ?: view.posterUrl, Modifier.fillMaxSize(), showName = false)
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Brush.verticalGradient(0.4f to Color.Transparent, 1f to background)),
            )
            Text(
                text = view.name,
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(horizontal = screenPadding())
                    .semantics { heading() },
                style = MaterialTheme.typography.displaySmall,
                fontWeight = FontWeight.Bold,
                maxLines = 4,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (facts.isNotEmpty()) {
            Text(
                text = facts.joinToString(" · "),
                modifier = Modifier.padding(horizontal = screenPadding(), vertical = 8.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Actions(
    view: TitleView,
    target: WatchLogic.Target?,
    progress: Map<String, Progress>,
    openMatch: () -> Unit,
    onPlay: (VideoFile, Boolean) -> Unit,
    onWatched: (List<VideoFile>, Boolean) -> Unit,
) {
    val resources = LocalContext.current.resources
    val state = target?.let { progress[it.file.progressKey] }
    val isStarted = state?.isStarted == true
    val hasHistory = view.title.files.any { progress.containsKey(it.progressKey) }
    val code = target?.episode?.let { episodeCode(resources, it) }

    Column(
        modifier = Modifier.padding(horizontal = screenPadding(), vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (target != null) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(onClick = { onPlay(target.file, false) }) {
                    Icon(painterResource(R.drawable.ic_play), contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        when {
                            code != null && hasHistory -> stringResource(R.string.resume_episode, code)
                            code != null -> stringResource(R.string.play_episode, code)
                            isStarted -> stringResource(R.string.resume)
                            else -> stringResource(R.string.play)
                        },
                    )
                }
                if (isStarted) {
                    OutlinedButton(onClick = { onPlay(target.file, true) }) {
                        Text(stringResource(R.string.from_start))
                    }
                }
            }
            val duration = state?.durationMs ?: 0L
            if (state != null && isStarted && duration > 0) {
                ProgressLine(state.fraction ?: 0f, Modifier.widthIn(max = 420.dp))
                val minutes = ((duration - state.positionMs) / 60_000).toInt().coerceAtLeast(1)
                Text(
                    text = stringResource(R.string.minutes_left, formatRuntime(resources, minutes)),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
        view.metadata?.overview?.let { overview ->
            Text(overview, Modifier.widthIn(max = 720.dp), style = MaterialTheme.typography.bodyLarge)
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            if (view.kind == TitleKind.MOVIE) {
                val isWatched = view.title.files.any { progress[it.progressKey]?.watched == true }
                WatchedButton(
                    isWatched = isWatched,
                    label = if (isWatched) R.string.mark_unwatched else R.string.mark_watched,
                    onClick = { onWatched(view.title.files, !isWatched) },
                )
            }
            TextButton(onClick = openMatch) { Text(stringResource(R.string.wrong_match)) }
        }
    }
}

@Composable
private fun WatchedButton(isWatched: Boolean, label: Int, onClick: () -> Unit) {
    TextButton(onClick = onClick) {
        Icon(
            painterResource(if (isWatched) R.drawable.ic_check else R.drawable.ic_circle),
            contentDescription = null,
        )
        Spacer(Modifier.width(8.dp))
        Text(stringResource(label))
    }
}

@Composable
private fun SeasonPicker(
    seasons: List<Int>,
    selected: Int?,
    onSelect: (Int) -> Unit,
    isWatched: Boolean,
    onWatched: (Boolean) -> Unit,
) {
    Column(Modifier.padding(top = 8.dp)) {
        LazyRow(
            contentPadding = PaddingValues(horizontal = screenPadding()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(seasons, key = { it }) { season ->
                FilterChip(
                    selected = season == selected,
                    onClick = { onSelect(season) },
                    label = {
                        Text(
                            if (season == 0) {
                                stringResource(R.string.season_specials)
                            } else {
                                stringResource(R.string.season_name, season)
                            },
                        )
                    },
                )
            }
        }
        Box(Modifier.padding(horizontal = (screenPadding() - 12.dp).coerceAtLeast(0.dp))) {
            WatchedButton(
                isWatched = isWatched,
                label = if (isWatched) R.string.season_mark_unwatched else R.string.season_mark_watched,
                onClick = { onWatched(!isWatched) },
            )
        }
    }
}

@Composable
private fun EpisodeRow(
    view: TitleView,
    episode: Episode,
    progress: Progress?,
    onPlay: () -> Unit,
    onWatched: (Boolean) -> Unit,
) {
    val resources = LocalContext.current.resources
    val info = view.episodeInfo(episode)
    val number = listOfNotNull(episode.number, episode.numberEnd).joinToString("–")
    val name = info?.title ?: episode.title
    val heading = if (name == null) {
        stringResource(R.string.episode_plain, number)
    } else {
        stringResource(R.string.episode_heading, number, name)
    }
    val isWatched = progress?.watched == true
    val code = episodeCode(resources, episode)
    val watchedLabel = stringResource(
        if (isWatched) R.string.episode_mark_unwatched else R.string.episode_mark_watched,
        code,
    )

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClickLabel = stringResource(R.string.play), onClick = onPlay)
            .padding(start = screenPadding(), top = 10.dp, bottom = 10.dp, end = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(if (isWideScreen()) 190.dp else 124.dp).clip(CardShape)) {
            Artwork(
                name = "${view.name} $number",
                imageUrl = TmdbImages.still(info?.stillPath) ?: view.backdropUrl,
                modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f),
                showName = false,
            )
            progress?.fraction?.let { ProgressLine(it, Modifier.align(Alignment.BottomCenter)) }
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(heading, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            val facts = listOfNotNull(
                info?.runtimeMinutes?.let { formatRuntime(resources, it) },
                if (isWatched) stringResource(R.string.watched) else null,
            )
            if (facts.isNotEmpty()) {
                Text(
                    text = facts.joinToString(" · "),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            info?.overview?.let { overview ->
                Text(
                    text = overview,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = if (isWideScreen()) 4 else 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        IconButton(onClick = { onWatched(!isWatched) }) {
            Icon(
                painterResource(if (isWatched) R.drawable.ic_check else R.drawable.ic_circle),
                contentDescription = watchedLabel,
                tint = if (isWatched) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun FileRow(file: VideoFile, progress: Progress?, onPlay: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClickLabel = stringResource(R.string.play), onClick = onPlay)
            .padding(horizontal = screenPadding(), vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(file.name, style = MaterialTheme.typography.bodyMedium)
        progress?.fraction?.let { ProgressLine(it, Modifier.widthIn(max = 420.dp)) }
    }
}
