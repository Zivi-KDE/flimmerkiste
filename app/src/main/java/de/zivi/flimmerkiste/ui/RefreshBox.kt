package de.zivi.flimmerkiste.ui

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import de.zivi.flimmerkiste.AppContainer
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val MIN_VISIBLE_MS = 500L

/** Nach unten ziehen liest die Ordner neu ein. Der Inhalt muss sich dafür scrollen lassen. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RefreshBox(container: AppContainer, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val scope = rememberCoroutineScope()
    var isRefreshing by remember { mutableStateOf(false) }
    PullToRefreshBox(
        isRefreshing = isRefreshing,
        onRefresh = {
            isRefreshing = true
            scope.launch {
                try {
                    val scan = container.library.rescan()
                    // Verschwindet die Anzeige sofort wieder, wirkt das Ziehen wie ein Fehler.
                    delay(MIN_VISIBLE_MS)
                    scan.join()
                } finally {
                    isRefreshing = false
                }
            }
        },
        modifier = modifier.fillMaxSize(),
    ) {
        content()
    }
}
