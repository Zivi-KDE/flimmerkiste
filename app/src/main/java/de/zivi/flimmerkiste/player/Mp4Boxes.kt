package de.zivi.flimmerkiste.player

/** Holt gleich ein größeres Stück, denn die Kopfdaten einer MP4-Datei liegen dicht beieinander. */
internal class WindowSource(private val source: ByteSource) : ByteSource {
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

    private companion object {
        /** Darin liegen die Kopfdaten eines üblichen Stücks samt dem Anfang der nächsten Box. */
        const val WINDOW = 16 * 1024
    }
}

/**
 * Liest den Aufbau von MP4-Dateien, die in Stücken geschrieben wurden (fragmentiertes MP4).
 *
 * Gelesen werden nur Kopfdaten, Bild und Ton werden übersprungen.
 *
 * @param shouldStop beendet das Lesen vorzeitig. Die Funktionen melden dann dasselbe wie bei einer kaputten Datei.
 */
internal class Mp4Boxes(
    private val source: ByteSource,
    private val shouldStop: () -> Boolean,
) {
    /** [end] liegt nie hinter dem Ende der umgebenden Box. Ragte sie darüber hinaus, ist [isComplete] false. */
    class Box(val type: String, val start: Long, val contentStart: Long, val end: Long, val isComplete: Boolean) {
        val length: Long get() = end - contentStart
    }

    /** [handler] ist bei Bild `vide` und bei Ton `soun`. */
    class Track(
        val id: Long,
        val timescale: Long,
        val handler: String,
        val defaultDuration: Long,
        val defaultFlags: Long,
    )

    /** Anteil einer Spur an einem Stück (`traf`). Die Vorgaben gelten für Einträge ohne eigene Angabe. */
    class Piece(
        val track: Track,
        val startTicks: Long,
        val defaultDuration: Long,
        val defaultFlags: Long,
        val runs: List<Box>,
    )

    // Aufbau der Datei

    /**
     * Geht die obersten Boxen der Reihe nach durch, bis [visit] false liefert.
     *
     * @return true, wenn das Ende der Datei erreicht wurde. Ein abgeschnittenes letztes Stück zählt als Ende.
     */
    fun walk(visit: (Box) -> Boolean): Boolean {
        var position = 0L
        var count = 0
        while (source.size - position >= SHORT_HEADER) {
            if (shouldStop() || ++count > MAX_BOXES) return false
            val box = readBox(position, source.size) ?: return false
            if (position == 0L && box.type !in FIRST_TYPES) return false
            if (!box.isComplete) return isCutOff(box)
            if (!visit(box)) return false
            position = box.end
        }
        return true
    }

    /** Eine abgebrochene Aufnahme endet mitten in einem Stück. Alles andere ist eine kaputte Größe. */
    private fun isCutOff(box: Box): Boolean =
        box.type == "mdat" || (box.type in CUT_TYPES && box.length <= MAX_CUT_LENGTH)

    /** Spuren in der Reihenfolge der Datei. Liefert null, wenn die Datei nicht in Stücken geschrieben ist. */
    fun readTracks(moov: Box): Map<Long, Track>? {
        val boxes = children(moov) ?: return null
        val extends = boxes.find("mvex") ?: return null

        val durations = HashMap<Long, Long>()
        val flags = HashMap<Long, Long>()
        for (box in children(extends).orEmpty()) {
            if (box.type != "trex") continue
            val data = content(box, 24) ?: continue
            val id = number(data, 4, 4)
            durations[id] = number(data, 12, 4)
            flags[id] = number(data, 20, 4)
        }

        val tracks = LinkedHashMap<Long, Track>()
        for (box in boxes) {
            if (box.type != "trak") continue
            val parts = children(box) ?: continue
            val id = parts.find("tkhd")?.let { fieldAfterDates(it) } ?: continue
            val media = parts.find("mdia")?.let { children(it) } ?: continue
            val timescale = media.find("mdhd")?.let { fieldAfterDates(it) } ?: continue
            if (timescale <= 0) continue
            val handler = media.find("hdlr")?.let { content(it, 12) }?.let { typeAt(it, 8) }.orEmpty()
            tracks[id] = Track(id, timescale, handler, durations[id] ?: 0L, flags[id] ?: 0L)
        }
        return tracks
    }

    /** Spurnummer in `tkhd` und Zeitmaß in `mdhd` stehen beide hinter zwei Zeitangaben mit 4 oder 8 Bytes. */
    private fun fieldAfterDates(box: Box): Long? {
        val data = content(box, 24) ?: return null
        return number(data, if (data[0].toInt() == 1) 20 else 12, 4)
    }

    // Ein Stück

    /**
     * Die Anteile der Spuren an einem Stück. Ein Eintrag ist null, wenn er kaputt ist oder seine Spur unbekannt.
     * Liefert insgesamt null, wenn sich das Stück gar nicht lesen lässt.
     */
    fun readPieces(moof: Box, tracks: Map<Long, Track>): List<Piece?>? =
        children(moof)?.filter { it.type == "traf" }?.map { readPiece(it, tracks) }

    private fun readPiece(traf: Box, tracks: Map<Long, Track>): Piece? {
        val parts = children(traf) ?: return null
        val header = parts.find("tfhd") ?: return null
        val start = content(header, 8) ?: return null
        val flags = number(start, 0, 4)
        val track = tracks[number(start, 4, 4)] ?: return null

        var defaultDuration = track.defaultDuration
        var defaultFlags = track.defaultFlags
        var offset = 8
        if (flags has BASE_OFFSET) offset += 8
        if (flags has DESCRIPTION) offset += 4
        if (flags has DEFAULT_DURATION) {
            defaultDuration = field(header, offset) ?: return null
            offset += 4
        }
        if (flags has DEFAULT_SIZE) offset += 4
        if (flags has DEFAULT_FLAGS) defaultFlags = field(header, offset) ?: return null

        val ticks = parts.find("tfdt")?.let { startTime(it) } ?: return null
        if (ticks !in 0..MAX_TICKS) return null
        return Piece(track, ticks, defaultDuration, defaultFlags, parts.filter { it.type == "trun" })
    }

    private fun startTime(tfdt: Box): Long? {
        val data = content(tfdt, 8) ?: return null
        if (data[0].toInt() != 1) return number(data, 4, 4)
        return content(tfdt, 12)?.let { number(it, 4, 8) }
    }

    /** Startzeit plus die Dauer aller Einträge. */
    fun endTicks(piece: Piece): Long? {
        var ticks = piece.startTicks
        for (run in piece.runs) {
            ticks += runTicks(run, piece.defaultDuration) ?: return null
            if (ticks > MAX_TICKS) return null
        }
        return ticks
    }

    /** Ob der erste Eintrag ein Schlüsselbild ist. Liefert null, wenn es keinen Eintrag gibt. */
    fun startsWithKeyFrame(piece: Piece): Boolean? {
        for (run in piece.runs) {
            val start = content(run, 8) ?: return null
            val flags = number(start, 0, 4)
            if (number(start, 4, 4) == 0L) continue
            val first = 8 + (if (flags has DATA_OFFSET) 4 else 0)
            val sampleFlags = when {
                flags has FIRST_FLAGS -> field(run, first)
                flags has SAMPLE_FLAGS ->
                    field(run, first + (if (flags has SAMPLE_DURATION) 4 else 0) + (if (flags has SAMPLE_SIZE) 4 else 0))
                else -> piece.defaultFlags
            } ?: return null
            return !(sampleFlags has IS_NO_KEY_FRAME)
        }
        return null
    }

    /** Summe der Dauern in einem `trun`. Ohne eigene Angaben gilt [defaultDuration] für jeden Eintrag. */
    private fun runTicks(trun: Box, defaultDuration: Long): Long? {
        val start = content(trun, 8) ?: return null
        val flags = number(start, 0, 4)
        val samples = number(start, 4, 4)
        if (samples > MAX_SAMPLES) return null
        if (!(flags has SAMPLE_DURATION)) return samples * defaultDuration

        // Jeder Eintrag hat je gesetztem Merkmal 4 Bytes. Die Dauer steht immer vorn.
        val entry = (flags and SAMPLE_FIELDS).countOneBits() * 4
        var position = trun.contentStart + 8 + (if (flags has DATA_OFFSET) 4 else 0) +
            (if (flags has FIRST_FLAGS) 4 else 0)
        if (samples * entry > trun.end - position) return null

        var ticks = 0L
        var left = samples.toInt()
        while (left > 0) {
            if (shouldStop()) return null
            val block = minOf(left, ENTRIES_PER_READ)
            val data = source.read(position, block * entry)
            if (data.size < block * entry) return null
            for (index in 0 until block) ticks += number(data, index * entry, 4)
            position += block * entry
            left -= block
        }
        return ticks
    }

    // Boxen

    /** Liefert null, wenn an [position] keine gültige Box beginnt. */
    fun readBox(position: Long, limit: Long): Box? {
        val head = source.read(position, LONG_HEADER)
        if (head.size < SHORT_HEADER) return null
        val short = number(head, 0, 4)
        val isLong = short == 1L
        if (isLong && head.size < LONG_HEADER) return null
        val header = if (isLong) LONG_HEADER else SHORT_HEADER
        val size = when {
            isLong -> number(head, 8, 8)
            // Größe 0 heißt: bis zum Ende.
            short == 0L -> limit - position
            else -> short
        }
        // Trifft auch 64-Bit-Größen, die als negative Zahl ankommen.
        if (size < header || limit - position < header) return null
        val isComplete = size <= limit - position
        return Box(
            type = typeAt(head, 4),
            start = position,
            contentStart = position + header,
            end = if (isComplete) position + size else limit,
            isComplete = isComplete,
        )
    }

    /** Liefert null, sobald eine der inneren Boxen nicht in [parent] passt. */
    private fun children(parent: Box): List<Box>? {
        val result = ArrayList<Box>()
        var position = parent.contentStart
        while (parent.end - position >= SHORT_HEADER) {
            if (shouldStop() || result.size >= MAX_CHILDREN) return null
            val box = readBox(position, parent.end) ?: return null
            if (!box.isComplete) return null
            result += box
            position = box.end
        }
        return result
    }

    private fun List<Box>.find(type: String): Box? = firstOrNull { it.type == type }

    /** Die ersten [count] Bytes des Inhalts oder null, wenn er kürzer ist. */
    fun content(box: Box, count: Int): ByteArray? {
        if (box.length < count) return null
        return source.read(box.contentStart, count).takeIf { it.size == count }
    }

    /** Vier Bytes an der Stelle [offset] des Inhalts. */
    private fun field(box: Box, offset: Int): Long? = content(box, offset + 4)?.let { number(it, offset, 4) }

    fun number(data: ByteArray, offset: Int, count: Int): Long {
        var value = 0L
        for (index in offset until offset + count) value = (value shl 8) or (data[index].toLong() and 0xFF)
        return value
    }

    fun typeAt(data: ByteArray, offset: Int): String = String(data, offset, 4, Charsets.ISO_8859_1)

    private infix fun Long.has(flag: Long): Boolean = this and flag != 0L

    private companion object {
        const val SHORT_HEADER = 8
        const val LONG_HEADER = 16

        /** Damit beginnt eine MP4-Datei. Alles andere wird gar nicht erst durchsucht. */
        val FIRST_TYPES = setOf("ftyp", "styp", "moov")
        val CUT_TYPES = setOf("styp", "sidx", "moof", "mfra")

        /** So viel Kopfdaten hat kein Stück. Reicht eine Box weiter, ist ihre Größe kaputt. */
        const val MAX_CUT_LENGTH = 16L * 1024 * 1024

        // Merkmale in tfhd
        const val BASE_OFFSET = 0x1L
        const val DESCRIPTION = 0x2L
        const val DEFAULT_DURATION = 0x8L
        const val DEFAULT_SIZE = 0x10L
        const val DEFAULT_FLAGS = 0x20L

        // Merkmale in trun
        const val DATA_OFFSET = 0x1L
        const val FIRST_FLAGS = 0x4L
        const val SAMPLE_DURATION = 0x100L
        const val SAMPLE_SIZE = 0x200L
        const val SAMPLE_FLAGS = 0x400L
        const val SAMPLE_FIELDS = 0xF00L

        /** Merkmal eines einzelnen Bildes: Es braucht andere Bilder. */
        const val IS_NO_KEY_FRAME = 0x10000L

        const val ENTRIES_PER_READ = 4_096

        // Grenzen gegen kaputte Dateien. Mit ihnen kann auch keine der Rechnungen überlaufen.
        const val MAX_BOXES = 200_000
        const val MAX_CHILDREN = 10_000
        const val MAX_SAMPLES = 10_000_000L
        const val MAX_TICKS = 1L shl 53
    }
}
