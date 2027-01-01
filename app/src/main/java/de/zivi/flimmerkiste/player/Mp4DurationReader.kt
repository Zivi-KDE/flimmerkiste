package de.zivi.flimmerkiste.player

/**
 * Bestimmt die Dauer von MP4-Dateien, die in Stücken geschrieben wurden (fragmentiertes MP4).
 *
 * Dort steht im Kopf keine Dauer. Sie ergibt sich aus dem letzten Stück: dessen Startzeit plus die Dauer aller
 * Bilder und Töne darin. Gelesen werden nur Kopfdaten, Bild und Ton werden übersprungen.
 *
 * @param shouldStop beendet die Suche vorzeitig. Dann gibt es kein Ergebnis, denn eine zu kurze Dauer wäre
 * schlimmer als keine: Der Film gälte zu früh als gesehen.
 */
class Mp4DurationReader(
    private val source: ByteSource,
    private val shouldStop: () -> Boolean = { false },
) {
    /** [end] liegt nie hinter dem Ende der umgebenden Box. Ragte sie darüber hinaus, ist [isComplete] false. */
    private class Box(val type: String, val contentStart: Long, val end: Long, val isComplete: Boolean) {
        val length: Long get() = end - contentStart
    }

    private class Track(val timescale: Long, val defaultDuration: Long)

    /** Liefert null, wenn es kein MP4 in Stücken ist oder sich keine glaubhafte Dauer ergibt. */
    fun durationMs(): Long? {
        var tracks: Map<Long, Track>? = null
        val fragments = ArrayList<Box>()
        var position = 0L
        var count = 0
        while (source.size - position >= SHORT_HEADER) {
            if (shouldStop() || ++count > MAX_BOXES) return null
            val box = readBox(position, source.size) ?: return null
            if (position == 0L && box.type !in FIRST_TYPES) return null
            if (!box.isComplete) {
                // Eine abgebrochene Aufnahme endet mitten in einem Stück. Alles andere ist eine kaputte Größe.
                if (box.type !in CUT_TYPES) return null
                break
            }
            if (box.type == "moov") {
                tracks = readTracks(box) ?: return null
            } else if (box.type == "moof") {
                // Bild und Ton können in getrennten Stücken liegen, deshalb zählen die letzten paar.
                if (fragments.size == KEPT_FRAGMENTS) fragments.removeAt(0)
                fragments += box
            }
            position = box.end
        }
        val known = tracks ?: return null
        val end = fragments.mapNotNull { fragmentEndMs(it, known) }.maxOrNull() ?: return null
        // Nach einem Abbruch kann gerade das letzte Stück fehlen.
        if (shouldStop()) return null
        return end.takeIf { it in 1..MAX_DURATION_MS }
    }

    // Kopf der Datei

    /** Liefert null, wenn die Datei nicht in Stücken geschrieben ist. */
    private fun readTracks(moov: Box): Map<Long, Track>? {
        val boxes = children(moov) ?: return null
        val extends = boxes.find("mvex") ?: return null

        val defaults = HashMap<Long, Long>()
        for (box in children(extends).orEmpty()) {
            if (box.type != "trex") continue
            val data = content(box, 16) ?: continue
            defaults[number(data, 4, 4)] = number(data, 12, 4)
        }

        val tracks = HashMap<Long, Track>()
        for (box in boxes) {
            if (box.type != "trak") continue
            val parts = children(box) ?: continue
            val id = parts.find("tkhd")?.let { fieldAfterDates(it) } ?: continue
            val media = parts.find("mdia")?.let { children(it) } ?: continue
            val timescale = media.find("mdhd")?.let { fieldAfterDates(it) } ?: continue
            if (timescale > 0) tracks[id] = Track(timescale, defaults[id] ?: 0L)
        }
        return tracks
    }

    /** Spurnummer in `tkhd` und Zeitmaß in `mdhd` stehen beide hinter zwei Zeitangaben mit 4 oder 8 Bytes. */
    private fun fieldAfterDates(box: Box): Long? {
        val data = content(box, 24) ?: return null
        return number(data, if (data[0].toInt() == 1) 20 else 12, 4)
    }

    // Ein Stück

    private fun fragmentEndMs(moof: Box, tracks: Map<Long, Track>): Long? =
        children(moof).orEmpty()
            .filter { it.type == "traf" }
            .mapNotNull { trackEndMs(it, tracks) }
            .maxOrNull()

    private fun trackEndMs(traf: Box, tracks: Map<Long, Track>): Long? {
        val parts = children(traf) ?: return null
        val header = parts.find("tfhd") ?: return null
        val start = content(header, 8) ?: return null
        val flags = number(start, 0, 4)
        val track = tracks[number(start, 4, 4)] ?: return null

        var defaultDuration = track.defaultDuration
        if (flags and HAS_DEFAULT_DURATION != 0L) {
            val offset = 8 + (if (flags and HAS_BASE_OFFSET != 0L) 8 else 0) +
                (if (flags and HAS_DESCRIPTION != 0L) 4 else 0)
            val data = content(header, offset + 4) ?: return null
            defaultDuration = number(data, offset, 4)
        }

        var ticks = parts.find("tfdt")?.let { startTime(it) } ?: return null
        if (ticks !in 0..MAX_TICKS) return null
        for (box in parts) {
            if (box.type != "trun") continue
            ticks += runTicks(box, defaultDuration) ?: return null
            if (ticks > MAX_TICKS) return null
        }
        return ticks * 1000 / track.timescale
    }

    private fun startTime(tfdt: Box): Long? {
        val data = content(tfdt, 8) ?: return null
        if (data[0].toInt() != 1) return number(data, 4, 4)
        return content(tfdt, 12)?.let { number(it, 4, 8) }
    }

    /** Summe der Dauern in einem `trun`. Ohne eigene Angaben gilt [defaultDuration] für jeden Eintrag. */
    private fun runTicks(trun: Box, defaultDuration: Long): Long? {
        val start = content(trun, 8) ?: return null
        val flags = number(start, 0, 4)
        val samples = number(start, 4, 4)
        if (samples > MAX_SAMPLES) return null
        if (flags and HAS_SAMPLE_DURATION == 0L) return samples * defaultDuration

        // Jeder Eintrag hat je gesetztem Merkmal 4 Bytes. Die Dauer steht immer vorn.
        val entry = (flags and SAMPLE_FIELDS).countOneBits() * 4
        var position = trun.contentStart + 8 + (if (flags and HAS_DATA_OFFSET != 0L) 4 else 0) +
            (if (flags and HAS_FIRST_FLAGS != 0L) 4 else 0)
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
    private fun readBox(position: Long, limit: Long): Box? {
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
            type = String(head, 4, 4, Charsets.ISO_8859_1),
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
    private fun content(box: Box, count: Int): ByteArray? {
        if (box.length < count) return null
        return source.read(box.contentStart, count).takeIf { it.size == count }
    }

    private fun number(data: ByteArray, offset: Int, count: Int): Long {
        var value = 0L
        for (index in offset until offset + count) value = (value shl 8) or (data[index].toLong() and 0xFF)
        return value
    }

    private companion object {
        const val SHORT_HEADER = 8
        const val LONG_HEADER = 16

        /** Damit beginnt eine MP4-Datei. Alles andere wird gar nicht erst durchsucht. */
        val FIRST_TYPES = setOf("ftyp", "styp", "moov")
        val CUT_TYPES = setOf("moof", "mdat", "mfra")

        // Merkmale in tfhd
        const val HAS_BASE_OFFSET = 0x1L
        const val HAS_DESCRIPTION = 0x2L
        const val HAS_DEFAULT_DURATION = 0x8L

        // Merkmale in trun
        const val HAS_DATA_OFFSET = 0x1L
        const val HAS_FIRST_FLAGS = 0x4L
        const val HAS_SAMPLE_DURATION = 0x100L
        const val SAMPLE_FIELDS = 0xF00L

        const val KEPT_FRAGMENTS = 4
        const val ENTRIES_PER_READ = 4_096

        // Grenzen gegen kaputte Dateien. Mit ihnen kann auch keine der Rechnungen überlaufen.
        const val MAX_BOXES = 200_000
        const val MAX_CHILDREN = 10_000
        const val MAX_SAMPLES = 10_000_000L
        const val MAX_TICKS = 1L shl 53
        const val MAX_DURATION_MS = 1_000L * 60 * 60 * 1_000
    }
}
