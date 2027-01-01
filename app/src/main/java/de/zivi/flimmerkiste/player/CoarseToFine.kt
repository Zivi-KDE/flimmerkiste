package de.zivi.flimmerkiste.player

/**
 * Die Stellen 1 bis [places] - 1, erst grob über die ganze Datei verteilt, dann immer feiner. Jede kommt genau
 * einmal vor. So taugt auch das Ergebnis einer abgebrochenen Suche.
 */
internal fun coarseToFine(places: Int): Sequence<Int> = sequence {
    var stride = COARSE_STRIDE
    while (stride >= 1) {
        for (place in stride until places step stride) {
            if (stride == COARSE_STRIDE || place % (stride * 2) != 0) yield(place)
        }
        stride /= 2
    }
}

/** Muss eine Zweierpotenz sein. */
private const val COARSE_STRIDE = 32
