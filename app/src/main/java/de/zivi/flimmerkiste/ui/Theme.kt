package de.zivi.flimmerkiste.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val Amber = Color(0xFFF2A93B)
private val Night = Color(0xFF0E0C0A)
private val Cream = Color(0xFFF3ECE2)

private val FlimmerkisteColors = darkColorScheme(
    primary = Amber,
    onPrimary = Color(0xFF231500),
    primaryContainer = Color(0xFF4D3408),
    onPrimaryContainer = Color(0xFFFFDDA8),
    secondary = Color(0xFFD9C2A3),
    onSecondary = Color(0xFF2B2013),
    secondaryContainer = Color(0xFF3A2C18),
    onSecondaryContainer = Color(0xFFFFDDA8),
    background = Night,
    onBackground = Cream,
    surface = Night,
    onSurface = Cream,
    surfaceVariant = Color(0xFF26211B),
    onSurfaceVariant = Color(0xFFB9AEA0),
    surfaceContainer = Color(0xFF15120F),
    surfaceContainerHigh = Color(0xFF1F1B16),
    surfaceContainerHighest = Color(0xFF29241D),
    outline = Color(0xFF6E6457),
    outlineVariant = Color(0xFF3A332A),
    error = Color(0xFFFFB59C),
    onError = Color(0xFF4A1400),
)

@Composable
fun FlimmerkisteTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = FlimmerkisteColors, content = content)
}
