package de.zivi.flimmerkiste.player

/** Kennt den Aufbau der Pakete in MPEG-TS-Dateien. */
internal object TsPackets {
    const val SIZE = 188
    const val SYNC: Byte = 0x47

    /** So viele Pakete hintereinander müssen stimmen. Ein einzelnes Sync-Byte kommt auch in Bilddaten vor. */
    private const val CHECKED = 5

    /** Anfang des ersten Pakets ab [from] oder -1. */
    fun findStart(bytes: ByteArray, from: Int = 0): Int {
        for (offset in from..bytes.size - SIZE * (CHECKED - 1) - 1) {
            var matches = 0
            while (matches < CHECKED && bytes[offset + matches * SIZE] == SYNC) matches++
            if (matches == CHECKED) return offset
        }
        return -1
    }

    /** Ob [head], der Anfang einer Datei, nach MPEG-TS aussieht. Vor dem ersten Paket darf ein Rest stehen. */
    fun isTransportStream(head: ByteArray): Boolean = findStart(head) in 0 until SIZE
}

/**
 * Baut Sprungstellen für MPEG-TS-Dateien, in denen Media3 an Anfang oder Ende keine Zeitmarke (PCR) findet.
 *
 * Gelesen wird nur an gleichmäßig verteilten Stellen. Die Zeit einer Stelle ist der Abstand zur ersten Marke.
 *
 * @param places Anzahl der Stellen, an denen gesucht wird
 * @param shouldStop beendet die Suche vorzeitig. Was bis dahin gefunden wurde, zählt trotzdem, aber die Dauer
 * bleibt dann unbekannt.
 */
class TsIndexer(
    private val source: ByteSource,
    private val places: Int = DEFAULT_PLACES,
    private val shouldStop: () -> Boolean = { false },
) {
    /** Eine Zeitmarke mit dem Anfang ihres Pakets. [ticks] zählt in 1/90000 Sekunden und hat 33 Bit. */
    private class Clock(val position: Long, val ticks: Long)

    /** Spur, aus der die Zeitmarken kommen. Es zählt die, in der die erste steht. */
    private var clockPid = UNKNOWN_PID

    /** Liefert null, wenn es keine TS-Datei ist oder sich zu wenig finden lässt. */
    fun build(): SeekIndex? {
        if (!TsPackets.isTransportStream(source.read(0, CHUNK))) return null
        val first = findForward(0, minOf(source.size, MAX_EDGE)) ?: return null
        val last = findLast()

        val found = ArrayList<Clock>()
        found += first
        if (last != null) found += last
        val isComplete = probe(first.position, found)

        // Die Datei beginnt schon vor der ersten Marke.
        val positions = arrayListOf(0L)
        val times = arrayListOf(0L)
        var before = first
        var elapsed = 0L
        var isRising = true
        for (clock in found.distinctBy { it.position }.sortedBy { it.position }) {
            // Nach gut 26 Stunden beginnt die Zählung wieder bei 0. Der Abstand stimmt trotzdem.
            val step = (clock.ticks - before.ticks) and CLOCK_MASK
            if (step > CLOCK_MASK / 2) {
                // Die Zeit springt zurück. Dahinter passt sie nicht mehr zur Zeit des Players.
                isRising = false
                break
            }
            if (step == 0L) continue
            elapsed += step
            before = clock
            positions += clock.position
            times += elapsed * 100 / 9
        }
        if (times.size < 2) return null
        return SeekIndex(
            timesUs = times.toLongArray(),
            positions = positions.toLongArray(),
            durationUs = if (isComplete && isRising && last != null) times.last() else null,
        )
    }

    // Suche

    /**
     * Erst grob über die ganze Datei, dann immer feiner. So taugt auch ein abgebrochener Durchlauf.
     *
     * @return false nach einem Abbruch
     */
    private fun probe(start: Long, found: MutableList<Clock>): Boolean {
        val span = source.size - start
        // Aufgerundet, damit zwischen zwei Abschnitten kein Byte ausgelassen wird.
        val limit = (span / places + 1).coerceAtMost(MAX_SCAN)
        var stride = COARSE_STRIDE
        while (stride >= 1) {
            for (place in stride until places step stride) {
                if (stride != COARSE_STRIDE && place % (stride * 2) == 0) continue
                if (shouldStop()) return false
                val from = start + span * place / places
                findForward(from, minOf(from + limit, source.size))?.let { found += it }
            }
            stride /= 2
        }
        return !shouldStop()
    }

    private fun findForward(from: Long, until: Long): Clock? {
        var position = from
        while (position < until && !shouldStop()) {
            val bytes = source.read(position, CHUNK)
            search(bytes, position, wantsLast = false)?.let { return it }
            if (bytes.size < CHUNK) return null
            // Ein Paket kann über die Grenze zweier Stücke reichen.
            position += CHUNK - TsPackets.SIZE
        }
        return null
    }

    private fun findLast(): Clock? {
        val lowest = maxOf(0L, source.size - MAX_EDGE)
        var end = source.size
        while (!shouldStop()) {
            val start = maxOf(lowest, end - CHUNK)
            search(source.read(start, (end - start).toInt()), start, wantsLast = true)?.let { return it }
            if (start == lowest) return null
            end = start + TsPackets.SIZE
        }
        return null
    }

    /** Sucht in [bytes], die in der Datei bei [base] stehen. */
    private fun search(bytes: ByteArray, base: Long, wantsLast: Boolean): Clock? {
        var found: Clock? = null
        var offset = TsPackets.findStart(bytes)
        while (offset >= 0 && offset + TsPackets.SIZE <= bytes.size) {
            if (bytes[offset] != TsPackets.SYNC) {
                // Hier steht etwas, das kein Paket ist. Dahinter kann es weitergehen.
                offset = TsPackets.findStart(bytes, offset + 1)
                continue
            }
            val ticks = clockAt(bytes, offset)
            if (ticks != null) {
                found = Clock(base + offset, ticks)
                if (!wantsLast) return found
            }
            offset += TsPackets.SIZE
        }
        return found
    }

    /** Zeitmarke im Paket bei [offset] oder null. Sie steht im Zusatzfeld zwischen Kopf und Inhalt. */
    private fun clockAt(bytes: ByteArray, offset: Int): Long? {
        fun byte(index: Int): Int = bytes[offset + index].toInt() and 0xFF
        val isDamaged = byte(1) and 0x80 != 0
        val hasField = byte(3) and 0x20 != 0
        if (isDamaged || !hasField || byte(4) < CLOCK_FIELD || byte(5) and 0x10 == 0) return null
        val pid = (byte(1) and 0x1F shl 8) or byte(2)
        if (clockPid == UNKNOWN_PID) clockPid = pid
        if (pid != clockPid) return null
        return (byte(6).toLong() shl 25) or (byte(7).toLong() shl 17) or (byte(8).toLong() shl 9) or
            (byte(9).toLong() shl 1) or (byte(10).toLong() shr 7)
    }

    private companion object {
        const val DEFAULT_PLACES = 200
        const val COARSE_STRIDE = 16
        const val UNKNOWN_PID = -1

        /** Mindestlänge des Zusatzfelds mit Zeitmarke: ein Byte für die Merkmale, sechs für die Marke. */
        const val CLOCK_FIELD = 7
        const val CLOCK_MASK = (1L shl 33) - 1

        const val CHUNK = TsPackets.SIZE * 700
        const val MAX_SCAN = 8L * 1024 * 1024

        /** So weit wird am Anfang und am Ende höchstens gesucht. */
        const val MAX_EDGE = 32L * 1024 * 1024
    }
}
