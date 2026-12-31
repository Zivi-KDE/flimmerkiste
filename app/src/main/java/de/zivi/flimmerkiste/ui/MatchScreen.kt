package de.zivi.flimmerkiste.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import de.zivi.flimmerkiste.AppContainer
import de.zivi.flimmerkiste.R
import de.zivi.flimmerkiste.data.TitleView
import de.zivi.flimmerkiste.data.TmdbException
import de.zivi.flimmerkiste.data.TmdbHit
import de.zivi.flimmerkiste.data.TmdbImages
import de.zivi.flimmerkiste.data.TmdbProblem
import kotlinx.coroutines.launch

/** Sucht von Hand nach dem richtigen Eintrag bei TMDB. */
@Composable
fun MatchScreen(container: AppContainer, titleId: String, onBack: () -> Unit) {
    val views by container.views.collectAsState()
    val view = remember(views, titleId) { views?.firstOrNull { it.id == titleId } }

    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding()) {
        ScreenHeader(stringResource(R.string.match_title), onBack)
        when {
            views == null -> Loading(stringResource(R.string.loading))
            view == null -> CenterMessage(title = null, text = stringResource(R.string.title_gone))
            else -> MatchContent(container, view, onBack)
        }
    }
}

@Composable
private fun MatchContent(container: AppContainer, view: TitleView, onDone: () -> Unit) {
    var query by rememberSaveable { mutableStateOf(view.title.name) }
    var hits by remember { mutableStateOf<List<TmdbHit>?>(null) }
    var problem by remember { mutableStateOf<TmdbProblem?>(null) }
    var isBusy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current

    // Führt eine Anfrage aus und zeigt Fehler von TMDB als Text an.
    val request: (suspend () -> Unit) -> Unit = { action ->
        if (!isBusy) {
            isBusy = true
            problem = null
            scope.launch {
                try {
                    action()
                } catch (e: TmdbException) {
                    problem = e.problem
                } finally {
                    isBusy = false
                }
            }
        }
    }
    val search: () -> Unit = {
        focus.clearFocus()
        val text = query.trim()
        if (text.isEmpty()) {
            hits = emptyList()
        } else {
            request { hits = container.metadata.search(view.kind, text) }
        }
    }

    LaunchedEffect(view.id) { search() }

    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = screenPadding()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            modifier = Modifier.weight(1f),
            label = { Text(stringResource(R.string.search_hint)) },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { search() }),
            singleLine = true,
            shape = CardShape,
        )
        TextButton(onClick = search, enabled = !isBusy) { Text(stringResource(R.string.match_search)) }
    }
    TextButton(
        onClick = {
            request {
                container.metadata.chooseNone(view.title)
                onDone()
            }
        },
        modifier = Modifier.padding(horizontal = (screenPadding() - 12.dp)),
        enabled = !isBusy,
    ) {
        Text(stringResource(R.string.match_none))
    }

    val found = hits
    val currentProblem = problem
    when {
        currentProblem == TmdbProblem.NO_KEY ->
            CenterMessage(title = null, text = stringResource(R.string.match_needs_key))
        currentProblem != null -> CenterMessage(title = null, text = stringResource(problemText(currentProblem)))
        isBusy || found == null -> Loading(stringResource(R.string.loading))
        found.isEmpty() -> CenterMessage(title = null, text = stringResource(R.string.match_nothing))
        else -> LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
            items(found, key = { it.id }) { hit ->
                HitRow(hit) {
                    request {
                        container.metadata.choose(view.title, hit.id)
                        onDone()
                    }
                }
            }
        }
    }
}

@Composable
private fun HitRow(hit: TmdbHit, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = screenPadding(), vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Box(Modifier.width(72.dp).clip(CardShape)) {
            Artwork(
                name = hit.displayTitle,
                imageUrl = TmdbImages.poster(hit.posterPath),
                modifier = Modifier.fillMaxWidth().aspectRatio(2f / 3f),
                showName = false,
            )
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(hit.displayTitle, fontWeight = FontWeight.SemiBold)
            hit.year?.let { Text(it.toString(), color = MaterialTheme.colorScheme.onSurfaceVariant) }
            Text(
                text = hit.overview.orEmpty(),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
