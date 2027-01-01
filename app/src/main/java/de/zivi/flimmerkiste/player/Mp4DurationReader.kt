package de.zivi.flimmerkiste.player

/**
 * Bestimmt die Dauer von MP4-Dateien, die in Stücken geschrieben wurden (fragmentiertes MP4).
 *
 * Dort steht im Kopf keine Dauer. Sie ergibt sich aus dem letzten Stück: dessen Startzeit plus die Dauer aller
 * Bilder und Töne darin. Gebraucht wird das nur, wenn [Mp4Indexer] die Dauer nicht schon geliefert hat.
 *
 * @param shouldStop beendet die Suche vorzeitig. Dann gibt es kein Ergebnis, denn eine zu kurze Dauer wäre
 * schlimmer als keine: Der Film gälte zu früh als gesehen.
 */
class Mp4DurationReader(
    source: ByteSource,
    private val shouldStop: () -> Boolean = { false },
) {
    private val boxes = Mp4Boxes(source, shouldStop)

    /** Liefert null, wenn es kein MP4 in Stücken ist oder sich keine glaubhafte Dauer ergibt. */
    fun durationMs(): Long? {
        var tracks: Map<Long, Mp4Boxes.Track>? = null
        val fragments = ArrayList<Mp4Boxes.Box>()
        val isWhole = boxes.walk { box ->
            if (box.type == "moov") {
                tracks = boxes.readTracks(box)
                tracks != null
            } else {
                if (box.type == "moof") {
                    // Bild und Ton können in getrennten Stücken liegen, deshalb zählen die letzten paar.
                    if (fragments.size == KEPT_FRAGMENTS) fragments.removeAt(0)
                    fragments += box
                }
                true
            }
        }
        val known = tracks
        if (!isWhole || known == null) return null
        val end = fragments.mapNotNull { fragmentEndMs(it, known) }.maxOrNull() ?: return null
        // Nach einem Abbruch kann gerade das letzte Stück fehlen.
        if (shouldStop()) return null
        return end.takeIf { it in 1..MAX_DURATION_MS }
    }

    private fun fragmentEndMs(moof: Mp4Boxes.Box, tracks: Map<Long, Mp4Boxes.Track>): Long? =
        boxes.readPieces(moof, tracks).orEmpty()
            .filterNotNull()
            .mapNotNull { piece -> boxes.endTicks(piece)?.let { it * 1000 / piece.track.timescale } }
            .maxOrNull()

    private companion object {
        const val KEPT_FRAGMENTS = 4
        const val MAX_DURATION_MS = 1_000L * 60 * 60 * 1_000
    }
}
