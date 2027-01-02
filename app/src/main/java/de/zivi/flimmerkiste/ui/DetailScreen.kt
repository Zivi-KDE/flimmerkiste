package de.zivi.flimmerkiste.ui

import android.text.format.Formatter
import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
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
import androidx.compose.runtime.saveable.Saver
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import de.zivi.flimmerkiste.AppContainer
import de.zivi.flimmerkiste.R
import de.zivi.flimmerkiste.data.DeleteRules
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
    /** null, solange nichts zum Löschen ausgesucht wird. */
    var selection by rememberSaveable(titleId, stateSaver = SelectionSaver) { mutableStateOf<Set<String>?>(null) }
    var isAsking by rememberSaveable(titleId) { mutableStateOf(false) }
    val chosen = remember(view, selection) { DeleteRules.chosen(view?.title?.files.orEmpty(), selection.orEmpty()) }
    val endSelection = {
        selection = null
        isAsking = false
    }
    BackHandler(enabled = selection != null, onBack = endSelection)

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
                selection = selection,
                onSelection = { selection = it },
            )
        }
        Box(
            Modifier
                .statusBarsPadding()
                .padding(8.dp)
                .clip(CircleShape)
                .background(Color.Black.copy(alpha = 0.45f)),
        ) {
            SymbolButton(R.drawable.ic_back, R.string.back, if (selection == null) onBack else endSelection)
        }
        if (view != null && progress != null) {
            DeleteCorner(
                isSelecting = selection != null,
                chosen = chosen,
                onStart = {
                    val files = view.title.files
                    // Bei nur einer Datei gibt es nichts auszusuchen.
                    selection = if (files.size == 1) setOf(files.first().id) else emptySet()
                    isAsking = files.size == 1
                },
                onEnd = endSelection,
                onDelete = { isAsking = true },
                modifier = Modifier.align(Alignment.TopEnd).statusBarsPadding().padding(8.dp),
            )
            if (isAsking && chosen.isNotEmpty()) {
                DeleteDialog(
                    container = container,
                    files = chosen,
                    names = deleteNames(view, chosen),
                    onClose = { if (view.title.files.size == 1) endSelection() else isAsking = false },
                    onDeleted = { gone ->
                        endSelection()
                        if (gone.size == view.title.files.size) onBack()
                    },
                )
            }
        }
    }
}

/** Oben rechts: erst der Papierkorb, beim Auswählen dann die Größe und der Knopf zum Löschen. */
@Composable
private fun DeleteCorner(
    isSelecting: Boolean,
    chosen: List<VideoFile>,
    onStart: () -> Unit,
    onEnd: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shade = modifier.clip(CircleShape).background(Color.Black.copy(alpha = if (isSelecting) 0.75f else 0.45f))
    if (!isSelecting) {
        Box(shade) { SymbolButton(R.drawable.ic_delete, R.string.delete_select, onStart) }
        return
    }
    val size = Formatter.formatFileSize(LocalContext.current, DeleteRules.totalSize(chosen))
    Row(shade.padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        if (chosen.isNotEmpty()) {
            Text(stringResource(R.string.delete_selected, chosen.size, size), style = MaterialTheme.typography.bodyMedium)
            TextButton(
                onClick = onDelete,
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
            ) { Text(stringResource(R.string.delete_start)) }
        }
        SymbolButton(R.drawable.ic_close, R.string.delete_select_end, onEnd)
    }
}

@Composable
private fun deleteNames(view: TitleView, files: List<VideoFile>): String {
    val resources = LocalContext.current.resources
    if (view.kind != TitleKind.SERIES) return if (view.title.files.size == 1) view.name else files.joinToString("\n") { it.name }
    val ids = files.mapTo(HashSet()) { it.id }
    return view.name + ": " + view.title.episodes.filter { it.file.id in ids }.joinToString(", ") { episodeCode(resources, it) }
}

private val SelectionSaver = Saver<Set<String>?, ArrayList<String>>(
    // Das erste Feld hält fest, ob überhaupt ausgewählt wird. Eine leere Auswahl ist etwas anderes als keine.
    save = { ids -> ArrayList(listOf(if (ids == null) "nein" else "ja") + ids.orEmpty()) },
    restore = { saved -> if (saved.firstOrNull() == "ja") saved.drop(1).toSet() else null },
)

@Composable
private fun DetailContent(
    view: TitleView,
    progress: Map<String, Progress>,
    openMatch: () -> Unit,
    onPlay: (VideoFile, Boolean) -> Unit,
    onWatched: (List<VideoFile>, Boolean) -> Unit,
    selection: Set<String>?,
    onSelection: (Set<String>) -> Unit,
) {
    val title = view.title
    val target = remember(title, progress) { WatchLogic.playTarget(title, progress) }
    val seasons = remember(title) { title.episodes.map { it.season }.distinct() }
    // Geht es in einer anderen Staffel weiter, springt die Liste dorthin.
    var chosenSeason by rememberSaveable(view.id, target?.episode?.season) { mutableStateOf<Int?>(null) }
    val season = chosenSeason?.takeIf { it in seasons } ?: target?.episode?.season ?: seasons.firstOrNull()
    val episodes = remember(title, season) { title.episodes.filter { it.season == season } }
    val bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = bottom + 24.dp)) {
        item(key = "kopf") { Header(view) }
        item(key = "knoepfe") {
            Actions(view, target, progress, openMatch, onPlay, onWatched)
        }
        if (selection != null && title.files.size > 1) {
            item(key = "auswahl") {
                SelectionHint(
                    hasWatched = DeleteRules.watched(title.files, progress).isNotEmpty(),
                    onSelectWatched = { onSelection(selection + DeleteRules.watched(title.files, progress)) },
                )
            }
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
                    isSelected = selection?.contains(episode.file.id),
                    onSelect = { onSelection(DeleteRules.toggle(selection.orEmpty(), episode.file.id)) },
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
                FileRow(
                    file = file,
                    progress = progress[file.progressKey],
                    onPlay = { onPlay(file, false) },
                    isSelected = selection?.contains(file.id),
                    onSelect = { onSelection(DeleteRules.toggle(selection.orEmpty(), file.id)) },
                )
            }
        }
    }
}

@Composable
private fun SelectionHint(hasWatched: Boolean, onSelectWatched: () -> Unit) {
    Column(Modifier.padding(start = screenPadding(), end = screenPadding(), top = 12.dp)) {
        Text(stringResource(R.string.delete_select_hint), color = MaterialTheme.colorScheme.primary)
        if (hasWatched) {
            OutlinedButton(onClick = onSelectWatched, modifier = Modifier.padding(top = 8.dp)) {
                Text(stringResource(R.string.delete_select_watched))
            }
        }
    }
}

@Composable
private fun Header(view: TitleView) {
    val background = MaterialTheme.colorScheme.background
    val height = (LocalConfiguration.current.screenHeightDp * 0.5f).coerceIn(240f, 520f).dp

    Box(Modifier.fillMaxWidth().height(height)) {
        Artwork(
            name = view.name,
            imageUrl = view.backdropUrl ?: view.posterUrl,
            modifier = Modifier.fillMaxSize(),
            showName = false,
            frameOf = view.title.files.firstOrNull(),
        )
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
    val isContinuing = remember(view.title, progress) { WatchLogic.continueTarget(view.title, progress) != null }
    val code = target?.episode?.let { episodeCode(resources, it) }
    val facts = listOfNotNull(
        view.year?.toString(),
        view.metadata?.runtimeMinutes?.let { formatRuntime(resources, it) },
    )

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
                            isContinuing -> resumeLabel(target, isStarted)
                            code != null -> stringResource(R.string.play_episode, code)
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
            if (state != null) ResumeProgress(state)
        }
        if (facts.isNotEmpty()) {
            Text(facts.joinToString(" · "), color = MaterialTheme.colorScheme.onSurfaceVariant)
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
            // Bei vielen Staffeln stünde die gewählte sonst außerhalb des Bildes.
            state = rememberLazyListState(seasons.indexOf(selected).coerceAtLeast(0)),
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
    /** null, solange nicht ausgewählt wird. */
    isSelected: Boolean?,
    onSelect: () -> Unit,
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
            .rowClick(isSelected, onPlay, onSelect)
            .padding(start = screenPadding(), top = 10.dp, bottom = 10.dp, end = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(if (isWideScreen()) 190.dp else 124.dp).clip(CardShape)) {
            Artwork(
                name = "${view.name} $number",
                imageUrl = TmdbImages.still(info?.stillPath),
                modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f),
                showName = false,
                frameOf = episode.file,
                fallbackUrl = view.backdropUrl ?: view.posterUrl,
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
        if (isSelected != null) {
            SelectionBox(isSelected, code, onSelect)
        } else {
            IconButton(onClick = { onWatched(!isWatched) }) {
                Icon(
                    painterResource(if (isWatched) R.drawable.ic_check else R.drawable.ic_circle),
                    contentDescription = watchedLabel,
                    tint = if (isWatched) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun FileRow(
    file: VideoFile,
    progress: Progress?,
    onPlay: () -> Unit,
    isSelected: Boolean?,
    onSelect: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .rowClick(isSelected, onPlay, onSelect)
            .padding(horizontal = screenPadding(), vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(file.name, style = MaterialTheme.typography.bodyMedium)
            progress?.fraction?.let { ProgressLine(it, Modifier.widthIn(max = 420.dp)) }
        }
        if (isSelected != null) SelectionBox(isSelected, file.name, onSelect)
    }
}

/** Beim Auswählen hakt ein Tippen die Zeile an, sonst startet es die Wiedergabe. */
@Composable
private fun Modifier.rowClick(isSelected: Boolean?, onPlay: () -> Unit, onSelect: () -> Unit): Modifier =
    if (isSelected != null) {
        clickable(onClick = onSelect)
    } else {
        clickable(onClickLabel = stringResource(R.string.play), onClick = onPlay)
    }

@Composable
private fun SelectionBox(isSelected: Boolean, name: String, onSelect: () -> Unit) {
    val label = stringResource(R.string.delete_mark, name)
    Checkbox(
        checked = isSelected,
        onCheckedChange = { onSelect() },
        modifier = Modifier.semantics { contentDescription = label },
    )
}
