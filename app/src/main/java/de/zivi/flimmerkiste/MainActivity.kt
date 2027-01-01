package de.zivi.flimmerkiste

import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import de.zivi.flimmerkiste.ui.FlimmerkisteRoot
import de.zivi.flimmerkiste.ui.FlimmerkisteTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(SystemBarStyle.dark(Color.TRANSPARENT), SystemBarStyle.dark(Color.TRANSPARENT))
        val appContainer = container
        setContent {
            FlimmerkisteTheme {
                FlimmerkisteRoot(appContainer)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        container.onForeground()
    }

    override fun onStop() {
        container.onBackground()
        super.onStop()
    }
}
