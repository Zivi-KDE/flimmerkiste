package de.zivi.flimmerkiste.ui

import androidx.activity.compose.BackHandler
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import de.zivi.flimmerkiste.AppContainer
import de.zivi.flimmerkiste.R
import de.zivi.flimmerkiste.data.TitleKind
import de.zivi.flimmerkiste.player.PlayerActivity

private const val ROUTE_HOME = "home"
private const val ROUTE_MOVIES = "movies"
private const val ROUTE_SERIES = "series"
private const val ROUTE_SEARCH = "search"
private const val ROUTE_SETTINGS = "settings"
private const val DETAIL_PREFIX = "detail:"
private const val MATCH_PREFIX = "match:"

private enum class Tab(val route: String, @param:StringRes val label: Int, @param:DrawableRes val icon: Int) {
    HOME(ROUTE_HOME, R.string.nav_home, R.drawable.ic_home),
    MOVIES(ROUTE_MOVIES, R.string.nav_movies, R.drawable.ic_movie),
    SERIES(ROUTE_SERIES, R.string.nav_series, R.drawable.ic_series),
    SEARCH(ROUTE_SEARCH, R.string.nav_search, R.drawable.ic_search),
}

@Composable
fun FlimmerkisteRoot(container: AppContainer) {
    val settings by container.settings.collectAsState()
    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background,
        contentColor = MaterialTheme.colorScheme.onBackground,
    ) {
        val loaded = settings
        when {
            // Der kurze Moment beim Laden bleibt einfach dunkel.
            loaded == null -> Unit
            !loaded.welcomeDone -> WelcomeScreen(container, loaded)
            else -> MainNavigation(container)
        }
    }
}

@Composable
private fun MainNavigation(container: AppContainer) {
    var stack by rememberSaveable { mutableStateOf(listOf(ROUTE_HOME)) }
    val stateHolder = rememberSaveableStateHolder()
    val context = LocalContext.current
    val current = stack.last()

    val back: () -> Unit = {
        if (stack.size > 1) {
            val closed = stack.last()
            stack = stack.dropLast(1)
            // Beim nächsten Öffnen beginnt die Seite frisch, etwa bei der Staffel, in der es weitergeht.
            stateHolder.removeState(closed)
        }
    }
    val push: (String) -> Unit = { route -> if (stack.last() != route) stack = stack + route }
    val openTitle: (String) -> Unit = { id -> push(DETAIL_PREFIX + id) }
    val openSettings: () -> Unit = { push(ROUTE_SETTINGS) }
    val play: (String, String, Boolean) -> Unit = { titleId, fileId, startOver ->
        PlayerActivity.start(context, titleId, fileId, startOver)
    }

    BackHandler(enabled = stack.size > 1, onBack = back)

    Column(
        Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)),
    ) {
        AnimatedContent(
            targetState = current,
            modifier = Modifier.weight(1f),
            transitionSpec = { fadeIn(tween(260)) togetherWith fadeOut(tween(180)) },
            label = "Bildschirm",
        ) { route ->
            stateHolder.SaveableStateProvider(route) {
                when {
                    route == ROUTE_HOME -> HomeScreen(container, openTitle, openSettings, play)
                    route == ROUTE_MOVIES -> LibraryScreen(container, TitleKind.MOVIE, openTitle)
                    route == ROUTE_SERIES -> LibraryScreen(container, TitleKind.SERIES, openTitle)
                    route == ROUTE_SEARCH -> SearchScreen(container, openTitle)
                    route == ROUTE_SETTINGS -> SettingsScreen(container, back)
                    route.startsWith(DETAIL_PREFIX) -> {
                        val id = route.removePrefix(DETAIL_PREFIX)
                        DetailScreen(container, id, back, { push(MATCH_PREFIX + id) }, play)
                    }
                    route.startsWith(MATCH_PREFIX) ->
                        MatchScreen(container, route.removePrefix(MATCH_PREFIX), back)
                }
            }
        }
        AnimatedVisibility(
            visible = Tab.entries.any { it.route == current },
            enter = fadeIn() + expandVertically(),
            exit = fadeOut() + shrinkVertically(),
        ) {
            NavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainer) {
                Tab.entries.forEach { tab ->
                    NavigationBarItem(
                        selected = tab.route == current,
                        onClick = {
                            stack = if (tab == Tab.HOME) listOf(ROUTE_HOME) else listOf(ROUTE_HOME, tab.route)
                        },
                        icon = { Icon(painterResource(tab.icon), contentDescription = null) },
                        label = { Text(stringResource(tab.label)) },
                    )
                }
            }
        }
    }
}
