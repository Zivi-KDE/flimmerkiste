package de.zivi.flimmerkiste.ui

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import de.zivi.flimmerkiste.AppContainer
import de.zivi.flimmerkiste.R
import de.zivi.flimmerkiste.data.HomeCard
import de.zivi.flimmerkiste.data.HomeRow
import de.zivi.flimmerkiste.data.RowKind
import de.zivi.flimmerkiste.data.TitleView
import de.zivi.flimmerkiste.data.TmdbImages
import de.zivi.flimmerkiste.data.WatchLogic

@Composable
fun HomeScreen(
    container: AppContainer,
    openTitle: (String) -> Unit,
    openSettings: () -> Unit,
    play: (titleId: String, fileId: String, startOver: Boolean) -> Unit,
) {
    val home by container.home.collectAsState()
    val scan by container.library.scan.collectAsState()
    val state = home

    Box(Modifier.fillMaxSize()) {
        when {
            state == null -> Loading(stringResource(R.string.loading))
            state.rows.isEmpty() && scan.running -> Loading(
                stringResource(R.string.scanning) + "\n" +
                    pluralStringResource(R.plurals.scan_found, scan.found, scan.found),
            )
            state.rows.isEmpty() -> CenterMessage(
                title = stringResource(R.string.empty_title),
                text = stringResource(R.string.empty_text),
            ) {
                Button(onClick = openSettings) { Text(stringResource(R.string.empty_open_settings)) }
            }
            else -> LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
                val hero = state.hero
                if (hero != null) {
                    item(key = "hero", contentType = "hero") {
                        Hero(
                            view = hero,
                            onPlay = {
                                val progress = container.progress.entries.value.orEmpty()
                                WatchLogic.playTarget(hero.title, progress)?.let { play(hero.id, it.file.id, false) }
                            },
                            onInfo = { openTitle(hero.id) },
                        )
                    }
                }
                items(state.rows, key = { it.id }, contentType = { it.kind == RowKind.CONTINUE }) { row ->
                    TitleRow(row, openTitle, play)
                }
            }
        }
        TopBar(openSettings)
    }
}

@Composable
private fun TopBar(openSettings: () -> Unit) {
    val background = MaterialTheme.colorScheme.background
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(Brush.verticalGradient(listOf(background.copy(alpha = 0.85f), Color.Transparent)))
            .statusBarsPadding()
            .padding(start = screenPadding(), end = 4.dp, top = 4.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = stringResource(R.string.app_name),
            modifier = Modifier.weight(1f).semantics { heading() },
            color = MaterialTheme.colorScheme.primary,
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
        )
        SymbolButton(R.drawable.ic_settings, R.string.settings, openSettings)
    }
}

@Composable
private fun Hero(view: TitleView, onPlay: () -> Unit, onInfo: () -> Unit) {
    val heroHeight = (LocalConfiguration.current.screenHeightDp * 0.64f).coerceIn(300f, 640f).dp
    val background = MaterialTheme.colorScheme.background
    Crossfade(targetState = view, animationSpec = tween(500), label = "Titelbild") { shown ->
        Box(Modifier.fillMaxWidth().height(heroHeight)) {
            Artwork(
                name = shown.name,
                imageUrl = shown.backdropUrl ?: shown.posterUrl,
                modifier = Modifier.fillMaxSize(),
                showName = false,
            )
            Box(
                Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            0.35f to Color.Transparent,
                            0.75f to background.copy(alpha = 0.75f),
                            1f to background,
                        ),
                    ),
            )
            Column(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(horizontal = screenPadding(), vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = shown.name,
                    style = MaterialTheme.typography.displaySmall,
                    fontWeight = FontWeight.Bold,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
                val facts = listOfNotNull(shown.year?.toString()) + shown.genres.take(3)
                if (facts.isNotEmpty()) {
                    Text(facts.joinToString(" · "), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Button(onClick = onPlay) {
                        Icon(painterResource(R.drawable.ic_play), contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.play))
                    }
                    FilledTonalButton(onClick = onInfo) {
                        Icon(painterResource(R.drawable.ic_info), contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.more_info))
                    }
                }
            }
        }
    }
}

@Composable
private fun TitleRow(row: HomeRow, openTitle: (String) -> Unit, play: (String, String, Boolean) -> Unit) {
    val title = when (row.kind) {
        RowKind.CONTINUE -> stringResource(R.string.row_continue)
        RowKind.RECENT -> stringResource(R.string.row_recent)
        RowKind.SERIES -> stringResource(R.string.row_series)
        RowKind.MOVIES -> stringResource(R.string.row_movies)
        RowKind.GENRE -> row.genre.orEmpty()
    }
    Column(Modifier.padding(top = 22.dp)) {
        SectionTitle(title, Modifier.padding(horizontal = screenPadding()))
        LazyRow(
            contentPadding = PaddingValues(horizontal = screenPadding(), vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            items(row.cards, key = { it.view.id }) { card ->
                if (row.kind == RowKind.CONTINUE) {
                    ContinueCard(card, openTitle, play)
                } else {
                    PosterCard(card.view, onClick = { openTitle(card.view.id) }, Modifier.width(posterWidth()))
                }
            }
        }
    }
}

@Composable
private fun ContinueCard(card: HomeCard, openTitle: (String) -> Unit, play: (String, String, Boolean) -> Unit) {
    val target = card.target ?: return
    val resources = LocalContext.current.resources
    val view = card.view
    val episode = target.episode
    val code = episode?.let { episodeCode(resources, it) }
    val image = episode?.let { TmdbImages.still(view.episodeInfo(it)?.stillPath) } ?: view.backdropUrl ?: view.posterUrl
    val description = if (code == null) {
        stringResource(R.string.continue_card, view.name)
    } else {
        stringResource(R.string.continue_card_episode, view.name, code)
    }
    val infoLabel = stringResource(R.string.info_about, view.name)

    Column(Modifier.width(posterWidth() * 1.9f)) {
        Box(
            Modifier
                .semantics { contentDescription = description }
                .clip(CardShape)
                .clickable { play(view.id, target.file.id, false) },
        ) {
            Artwork(view.name, image, Modifier.fillMaxWidth().aspectRatio(16f / 9f))
            Icon(
                painterResource(R.drawable.ic_play),
                contentDescription = null,
                modifier = Modifier
                    .align(Alignment.Center)
                    .clip(CardShape)
                    .background(Color.Black.copy(alpha = 0.45f))
                    .padding(8.dp)
                    .size(28.dp),
                tint = Color.White,
            )
            card.fraction?.let { ProgressLine(it, Modifier.align(Alignment.BottomCenter)) }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = view.name,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (code != null) {
                    Text(
                        text = code,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
            IconButton(onClick = { openTitle(view.id) }) {
                Icon(painterResource(R.drawable.ic_info), contentDescription = infoLabel)
            }
        }
    }
}
