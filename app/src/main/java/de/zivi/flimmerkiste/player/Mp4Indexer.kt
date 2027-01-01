package de.zivi.flimmerkiste.player

/**
 * Baut Sprungstellen für MP4-Dateien in Stücken, die keine brauchbare Tabelle dafür haben.
 *
 * Das sind Dateien ganz ohne Tabelle (`sidx`, `mfra`) und solche mit einer kleinen Tabelle vor jedem Stück. Steht
 * eine Tabelle für die ganze Datei am Anfang oder am Ende, kommt Media3 selbst damit zurecht.
 *
 * Ein Durchlauf über die obersten Boxen liefert Sprungstellen und Dauer. Jede Instanz gilt für einen Durchlauf.
 *
 * @param shouldStop beendet die Suche vorzeitig. Was bis dahin gefunden wurde, zählt trotzdem, aber die Dauer
 * bleibt dann unbekannt.
 */
class Mp4Indexer(
    source: ByteSource,
    shouldStop: () -> Boolean = { false },
) {
    /** Ein Stück mit Bild. [soundTracks] sind die Tonspuren, die im selben Stück liegen. */
    private class Point(
        val position: Long,
        val timeUs: Long,
        val startsWithKeyFrame: Boolean,
        val soundTracks: Set<Long>,
    )

    private class SoundStart(val position: Long, val timeUs: Long)

    private val source = WindowSource(source)
    private val boxes = Mp4Boxes(this.source, shouldStop)

    private var tracks: Map<Long, Mp4Boxes.Track>? = null

    /** Die Bildspur. Gibt es keine, zählt die erste Spur. */
    private var mainTrack: Mp4Boxes.Track? = null
    private val points = ArrayList<Point>()
    private val sounds = LinkedHashMap<Long, ArrayList<SoundStart>>()

    /** Der bisher letzte Anteil jeder Spur. */
    private val latest = LinkedHashMap<Long, Mp4Boxes.Piece>()

    private var hasFragments = false
    private var hasTableBefore = false
    private var hasTableBetween = false
    private var hasTableAtEnd = false

    /** Liefert null, wenn es kein MP4 in Stücken ist oder Media3 eine eigene Tabelle hat. */
    fun build(): SeekIndex? {
        val isWhole = boxes.walk { visit(it) }
        if (!hasTableBetween && (hasTableBefore || hasTableAtEnd)) return null
        if (points.isEmpty()) return null

        // Ganz vorn beginnt auch die normale Wiedergabe. Diese Stelle zählt deshalb immer.
        val hasKeyFrames = points.any { it.startsWithKeyFrame }
        val chosen = points.filterIndexed { index, point -> index == 0 || !hasKeyFrames || point.startsWithKeyFrame }
        return SeekIndex(
            timesUs = LongArray(chosen.size) { chosen[it].timeUs },
            positions = positionsWithSound(chosen),
            durationUs = if (isWhole) durationUs() else null,
        )
    }

    // Durchlauf

    /** Liefert false, wenn sich das Weitersuchen nicht lohnt. */
    private fun visit(box: Mp4Boxes.Box): Boolean {
        when (box.type) {
            "moov" -> {
                val found = boxes.readTracks(box) ?: return false
                tracks = found
                mainTrack = found.values.firstOrNull { it.handler == "vide" } ?: found.values.firstOrNull()
            }
            "sidx" -> if (hasFragments) {
                hasTableBetween = true
            } else {
                hasTableBefore = true
                if (coversWholeFile(box)) return false
            }
            "mfra" -> hasTableAtEnd = true
            "moof" -> return visitFragment(box)
        }
        return true
    }

    private fun visitFragment(moof: Mp4Boxes.Box): Boolean {
        val known = tracks ?: return false
        if (!hasFragments) {
            hasFragments = true
            // Die Tabelle am Ende erspart den Weg durch die ganze Datei.
            if (!hasTableBefore && contentEnd < source.size) {
                hasTableAtEnd = true
                return false
            }
        }
        val pieces = boxes.readPieces(moof, known) ?: return false
        val soundTracks = HashSet<Long>()
        for (piece in pieces) {
            if (piece == null) return false
            // Springt die Zeit zurück, ist auf keine der Angaben mehr Verlass.
            val before = latest[piece.track.id]
            if (before != null && piece.startTicks < before.startTicks) return false
            val timeUs = timeUs(piece.startTicks, piece.track) ?: return false
            latest[piece.track.id] = piece
            if (piece.track.handler == "soun" && piece.track !== mainTrack && soundTracks.add(piece.track.id)) {
                val starts = sounds.getOrPut(piece.track.id) { ArrayList() }
                if (starts.isEmpty() || timeUs > starts.last().timeUs) starts += SoundStart(moof.start, timeUs)
            }
        }
        val main = pieces.firstOrNull { it?.track === mainTrack } ?: return true
        val startsWithKeyFrame = boxes.startsWithKeyFrame(main) ?: return true
        val timeUs = timeUs(main.startTicks, main.track) ?: return false
        if (points.isEmpty() || timeUs > points.last().timeUs) {
            points += Point(moof.start, timeUs, startsWithKeyFrame, soundTracks)
        }
        return true
    }

    // Vorhandene Tabellen

    /** Ende der Stücke: der Anfang von `mfra`, falls die Datei damit schließt, sonst das Dateiende. */
    private val contentEnd: Long by lazy {
        // Die letzte Box in mfra ist immer 16 Bytes lang und nennt am Schluss die Größe von mfra.
        val tail = this.source.read(this.source.size - TAIL, TAIL)
        if (tail.size < TAIL || boxes.number(tail, 0, 4) != TAIL.toLong() || boxes.typeAt(tail, 4) != "mfro") {
            this.source.size
        } else {
            val start = this.source.size - boxes.number(tail, 12, 4)
            if (boxes.readBox(start, this.source.size)?.type == "mfra") start else this.source.size
        }
    }

    /** Ob die Größen in diesem `sidx` bis ans Ende der Datei reichen. */
    private fun coversWholeFile(sidx: Mp4Boxes.Box): Boolean {
        val isWide = (boxes.content(sidx, 1) ?: return false)[0].toInt() != 0
        val headSize = if (isWide) 32 else 24
        val head = boxes.content(sidx, headSize) ?: return false
        val firstOffset = if (isWide) boxes.number(head, 20, 8) else boxes.number(head, 16, 4)
        if (firstOffset !in 0..source.size) return false
        val count = boxes.number(head, headSize - 2, 2).toInt()
        val data = boxes.content(sidx, headSize + count * SIDX_ENTRY) ?: return false
        var end = sidx.end + firstOffset
        // Das oberste Bit gehört nicht zur Größe.
        for (index in 0 until count) end += boxes.number(data, headSize + index * SIDX_ENTRY, 4) and 0x7FFFFFFFL
        return end >= contentEnd
    }

    // Ergebnis

    /**
     * Liegen Bild und Ton in getrennten Stücken, kann der passende Ton vor dem Bild stehen. Dann beginnt die
     * Sprungstelle schon dort, sonst fehlte er nach dem Springen kurz.
     */
    private fun positionsWithSound(chosen: List<Point>): LongArray {
        val soundEnds = sounds.keys.associateWith { id ->
            latest[id]?.let { piece -> boxes.endTicks(piece)?.let { timeUs(it, piece.track) } } ?: Long.MAX_VALUE
        }
        return LongArray(chosen.size) { index ->
            val point = chosen[index]
            val limit = point.timeUs + SOUND_TOLERANCE_US
            var position = point.position
            for ((id, starts) in sounds) {
                if (id in point.soundTracks) continue
                val found = starts.binarySearch { it.timeUs.compareTo(limit) }
                val matching = if (found >= 0) found else -found - 2
                // Davor gibt es noch keinen Ton oder danach keinen mehr.
                if (matching < 0) continue
                if (matching == starts.size - 1 && soundEnds.getValue(id) <= limit) continue
                position = minOf(position, starts[matching].position)
            }
            position
        }
    }

    /** Spätestes Ende aller Spuren. Lässt sich eines davon nicht lesen, bleibt die Dauer unbekannt. */
    private fun durationUs(): Long? {
        var end = 0L
        for (piece in latest.values) {
            val ticks = boxes.endTicks(piece) ?: return null
            end = maxOf(end, timeUs(ticks, piece.track) ?: return null)
        }
        return end.takeIf { it > 0 }
    }

    private fun timeUs(ticks: Long, track: Mp4Boxes.Track): Long? {
        val seconds = ticks / track.timescale
        if (seconds > MAX_SECONDS) return null
        return seconds * 1_000_000 + ticks % track.timescale * 1_000_000 / track.timescale
    }

    /** Holt gleich ein größeres Stück, denn die Kopfdaten liegen dicht beieinander. */
    private class WindowSource(private val source: ByteSource) : ByteSource {
        override val size: Long = source.size
        private var start = 0L
        private var data = ByteArray(0)

        override fun read(position: Long, count: Int): ByteArray {
            if (position < start || position + count > start + data.size) {
                data = source.read(position, maxOf(count, WINDOW))
                start = position
            }
            val offset = (position - start).toInt()
            return data.copyOfRange(offset, minOf(offset + count, data.size))
        }
    }

    private companion object {
        /** Darin liegen die Kopfdaten eines üblichen Stücks samt dem Anfang der nächsten Box. */
        const val WINDOW = 16 * 1024
        const val TAIL = 16
        const val SIDX_ENTRY = 12

        /** Ton und Bild beginnen selten auf die Millisekunde gleich. Dafür lohnt kein Stück mehr. */
        const val SOUND_TOLERANCE_US = 100_000L
        const val MAX_SECONDS = 1_000L * 60 * 60
    }
}
