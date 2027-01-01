package de.zivi.flimmerkiste.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import de.zivi.flimmerkiste.AppContainer
import de.zivi.flimmerkiste.R
import de.zivi.flimmerkiste.data.SearchEngine
import de.zivi.flimmerkiste.data.TitleKind
import de.zivi.flimmerkiste.data.TitleView

@Composable
private fun PosterGrid(views: List<TitleView>, openTitle: (String) -> Unit, modifier: Modifier = Modifier) {
    LazyVerticalGrid(
        columns = GridCells.Adaptive(if (isWideScreen()) 140.dp else 104.dp),
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = screenPadding(), end = screenPadding(), top = 8.dp, bottom = 24.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        items(views, key = { it.id }) { view ->
            PosterCard(view, onClick = { openTitle(view.id) }, Modifier.fillMaxWidth())
        }
    }
}

/** Alle Filme oder alle Serien, alphabetisch. */
@Composable
fun LibraryScreen(container: AppContainer, kind: TitleKind, openTitle: (String) -> Unit) {
    val views by container.views.collectAsState()
    val shown = remember(views, kind) { views?.filter { it.kind == kind }?.sortedBy { it.sortKey } }
    val isMovies = kind == TitleKind.MOVIE

    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        ScreenHeader(stringResource(if (isMovies) R.string.nav_movies else R.string.nav_series), onBack = null)
        when {
            shown == null -> Loading(stringResource(R.string.loading))
            shown.isEmpty() -> RefreshBox(container) {
                // In einer Liste, damit sich auch die leere Seite nach unten ziehen lässt.
                LazyColumn(Modifier.fillMaxSize()) {
                    item {
                        CenterMessage(
                            title = null,
                            text = stringResource(if (isMovies) R.string.empty_movies else R.string.empty_series),
                            modifier = Modifier.fillParentMaxSize(),
                        )
                    }
                }
            }
            else -> RefreshBox(container) { PosterGrid(shown, openTitle) }
        }
    }
}

@Composable
fun SearchScreen(container: AppContainer, openTitle: (String) -> Unit) {
    val views by container.views.collectAsState()
    var query by rememberSaveable { mutableStateOf("") }
    val hits = remember(views, query) { SearchEngine.search(views.orEmpty(), query) }
    val focus = LocalFocusManager.current

    Column(Modifier.fillMaxSize().statusBarsPadding().imePadding()) {
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = screenPadding(), vertical = 12.dp),
            label = { Text(stringResource(R.string.search_hint)) },
            leadingIcon = { Icon(painterResource(R.drawable.ic_search), contentDescription = null) },
            trailingIcon = {
                if (query.isNotEmpty()) {
                    SymbolButton(R.drawable.ic_close, R.string.search_clear, onClick = { query = "" })
                }
            },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
            singleLine = true,
            shape = CardShape,
        )
        when {
            query.isBlank() -> CenterMessage(title = null, text = stringResource(R.string.search_start))
            hits.isEmpty() -> CenterMessage(title = null, text = stringResource(R.string.search_nothing, query.trim()))
            else -> PosterGrid(hits, openTitle)
        }
    }
}
