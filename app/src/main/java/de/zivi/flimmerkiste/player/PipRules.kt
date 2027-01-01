package de.zivi.flimmerkiste.player

import kotlin.math.roundToInt

/**
 * Was das kleine Fenster über die Wiedergabe wissen muss.
 *
 * @param mayEnter ob es beim Verlassen der App erscheinen darf
 * @param showsPause ob der mittlere Knopf anhält oder startet
 * @param skipLabel Beschriftung zum Überspringen. Der Knopf ersetzt dann „10 Sekunden vor“, mehr als drei gibt es nicht.
 * @param aspect Breite des Bildes bei einer Höhe von [PipRules.SCALE], null solange sie unbekannt ist
 */
data class PipState(
    val mayEnter: Boolean = false,
    val showsPause: Boolean = false,
    val aspect: Int? = null,
    val skipLabel: Int? = null,
)

/** Regeln für das kleine Fenster (Bild-in-Bild). */
object PipRules {
    const val SCALE = 10_000

    // Android erlaubt 1:2,39 bis 2,39:1 und wirft außerhalb davon einen Fehler.
    private const val MIN_ASPECT = 4_185
    private const val MAX_ASPECT = 23_900

    /** Nur was läuft oder gleich läuft, kommt ins kleine Fenster. Der Countdown zur nächsten Folge zählt dazu. */
    fun mayEnter(willPlay: Boolean, isCountingDown: Boolean, hasProblem: Boolean, isFinished: Boolean): Boolean =
        !hasProblem && !isFinished && (willPlay || isCountingDown)

    /** @param pixelRatio Breite eines Bildpunkts im Verhältnis zu seiner Höhe */
    fun aspect(width: Int, height: Int, pixelRatio: Float): Int? {
        if (width <= 0 || height <= 0) return null
        val pixels = if (pixelRatio > 0f) pixelRatio.toDouble() else 1.0
        return (width * pixels / height * SCALE).roundToInt().coerceIn(MIN_ASPECT, MAX_ASPECT)
    }
}
