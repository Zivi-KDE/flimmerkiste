package de.zivi.flimmerkiste.player

/**
 * Baut Sprungstellen für FLV-Dateien, in deren Kopfdaten keine Liste der Schlüsselbilder steht.
 *
 * Gelesen wird nur an gleichmäßig verteilten Stellen. Dort wird der Anfang eines Tags gesucht und von da an das
 * nächste Schlüsselbild. Eine Sprungstelle ist der Anfang seines Tags.
 *
 * @param places Anzahl der Stellen, an denen gesucht wird
 * @param shouldStop beendet die Suche vorzeitig. Was bis dahin gefunden wurde, zählt trotzdem, aber die Dauer
 * bleibt dann unbekannt.
 */
class FlvIndexer(
    private val source: ByteSource,
    private val places: Int = DEFAULT_PLACES,
    private val shouldStop: () -> Boolean = { false },
) {
    /** [first] und [second] sind die ersten Bytes des Inhalts, -1 wenn es sie nicht gibt. */
    private class Tag(
        val position: Long,
        val type: Int,
        val dataSize: Int,
        val timeMs: Long,
        val first: Int,
        val second: Int,
    ) {
        val end: Long get() = position + TAG_HEADER + dataSize

        /** Hinter jedem Tag steht noch einmal seine Größe. */
        val next: Long get() = end + SIZE_FIELD

        private val isAvc: Boolean get() = type == VIDEO && first and 0x0F == CODEC_AVC

        /** Einstellungen für den Decoder, also weder Bild noch Ton. */
        val isSetup: Boolean
            get() = second == 0 && (isAvc || (type == AUDIO && first shr 4 == CODEC_AAC))

        val isKeyFrame: Boolean
            get() = type == VIDEO && first shr 4 == KEY_FRAME && (!isAvc || second == AVC_PICTURE)
    }

    private val window = WindowSource(source)

    /** Liefert null, wenn es keine FLV-Datei ist oder sich zu wenig finden lässt. */
    fun build(): SeekIndex? {
        val head = source.read(0, FILE_HEADER)
        if (head.size < FILE_HEADER || String(head, 0, 3, Charsets.ISO_8859_1) != "FLV") return null
        val start = number(head, 5, 4) + SIZE_FIELD
        if (start >= source.size) return null
        val startMs = readStartMs(start) ?: return null
        val lastMs = findLastMs(start)

        val found = ArrayList<Tag>()
        val isComplete = probe(start, found)

        // Ganz vorn liest der Player auch die Kopfdaten. Diese Stelle zählt immer.
        val positions = arrayListOf(0L)
        val times = arrayListOf(0L)
        var isRising = true
        for (tag in found.distinctBy { it.position }.sortedBy { it.position }) {
            val timeUs = (tag.timeMs - startMs) * 1000
            if (timeUs < times.last()) {
                // Die Zeit springt zurück. Ab hier ist auf sie kein Verlass mehr.
                isRising = false
                break
            }
            if (timeUs == times.last()) continue
            positions += tag.position
            times += timeUs
        }
        if (times.size < 2) return null
        val endUs = lastMs?.let { (it - startMs) * 1000 }
        return SeekIndex(
            timesUs = times.toLongArray(),
            positions = positions.toLongArray(),
            durationUs = endUs?.takeIf { isComplete && isRising && it >= times.last() },
        )
    }

    // Anfang und Ende

    /**
     * Die Zeit im Tag, die im Player als 0 gilt. Nennen die Kopfdaten eine Dauer, zählt Media3 ab 0, sonst ab dem
     * ersten Bild oder Ton.
     */
    private fun readStartMs(start: Long): Long? {
        var tag = readTag(start) ?: return null
        for (count in 0 until MAX_LEAD) {
            if (tag.type == SCRIPT) {
                if (statesDuration(tag)) return 0L
            } else if (!tag.isSetup) {
                return tag.timeMs
            }
            tag = readTag(tag.next) ?: return null
        }
        return null
    }

    /** Sucht nach dem Eintrag "duration" mit einer Zahl dahinter. */
    private fun statesDuration(script: Tag): Boolean {
        val data = source.read(script.position + TAG_HEADER, minOf(script.dataSize, MAX_SCRIPT))
        for (offset in 0..data.size - DURATION_KEY.size - 8) {
            if (DURATION_KEY.indices.all { data[offset + it] == DURATION_KEY[it] }) {
                return Double.fromBits(number(data, offset + DURATION_KEY.size, 8)) > 0
            }
        }
        return false
    }

    /** Die späteste Zeit am Ende der Datei. Reste hinter dem letzten Tag stören nicht. */
    private fun findLastMs(start: Long): Long? {
        for (tail in TAILS) {
            val from = maxOf(start, source.size - tail)
            var latest: Long? = null
            var tag = findTag(from, source.size)
            while (tag != null && !shouldStop()) {
                latest = maxOf(latest ?: 0L, tag.timeMs)
                // Nach einer kaputten Stelle kann es weitergehen.
                tag = following(tag) ?: findTag(tag.position + 1, source.size)
            }
            if (latest != null || from == start) return latest
        }
        return null
    }

    // Suche

    /** Liefert false nach einem Abbruch. */
    private fun probe(start: Long, found: MutableList<Tag>): Boolean {
        val span = source.size - start
        // Aufgerundet, damit zwischen zwei Abschnitten kein Byte ausgelassen wird.
        val limit = (span / places + 1).coerceAtMost(MAX_SCAN)
        for (place in coarseToFine(places)) {
            if (shouldStop()) return false
            val from = start + span * place / places
            findKeyFrame(from, minOf(from + limit, source.size))?.let { found += it }
        }
        return !shouldStop()
    }

    private fun findKeyFrame(from: Long, until: Long): Tag? {
        var tag = findTag(from, until)
        while (tag != null && tag.position < until && !shouldStop()) {
            if (tag.isKeyFrame) return tag
            tag = following(tag)
        }
        return null
    }

    /** Das erste Tag, das in diesem Bereich beginnt. */
    private fun findTag(from: Long, until: Long): Tag? {
        var position = from
        while (position < until && !shouldStop()) {
            val bytes = source.read(position, CHUNK)
            for (offset in 0..bytes.size - TAG_HEADER) {
                if (position + offset >= until) return null
                if (!looksLikeTag(bytes, offset)) continue
                val tag = readTag(position + offset) ?: continue
                if (isConfirmed(tag)) return tag
            }
            if (bytes.size < CHUNK) return null
            // Ein Kopf kann über die Grenze zweier Stücke reichen.
            position += CHUNK - TAG_HEADER + 1
        }
        return null
    }

    /** Die Nummer des Streams in den letzten drei Bytes des Kopfes ist immer 0. */
    private fun looksLikeTag(bytes: ByteArray, offset: Int): Boolean =
        bytes[offset].toInt() in TYPES && number(bytes, offset + 8, 3) == 0L

    /** Dieselben Bytes können zufällig im Bild stehen. Die wiederholte Größe dahinter stimmt dann nicht. */
    private fun isConfirmed(tag: Tag): Boolean {
        val bytes = window.read(tag.end, SIZE_FIELD + 1)
        if (bytes.size < SIZE_FIELD || number(bytes, 0, SIZE_FIELD) != (TAG_HEADER + tag.dataSize).toLong()) return false
        return bytes.size == SIZE_FIELD || bytes[SIZE_FIELD].toInt() in TYPES
    }

    private fun following(tag: Tag): Tag? = if (isConfirmed(tag)) readTag(tag.next) else null

    private fun readTag(position: Long): Tag? {
        val bytes = window.read(position, TAG_HEADER + 2)
        if (bytes.size < TAG_HEADER) return null
        val type = bytes[0].toInt()
        if (type !in TYPES) return null
        val dataSize = number(bytes, 1, 3).toInt()
        fun content(index: Int): Int =
            if (index < dataSize && TAG_HEADER + index < bytes.size) bytes[TAG_HEADER + index].toInt() and 0xFF else -1
        return Tag(
            position = position,
            type = type,
            dataSize = dataSize,
            // Das vierte Byte erweitert die Zeit nach oben. Ohne es wäre nach gut viereinhalb Stunden Schluss.
            timeMs = (number(bytes, 7, 1) shl 24) or number(bytes, 4, 3),
            first = content(0),
            second = content(1),
        )
    }

    private fun number(data: ByteArray, offset: Int, count: Int): Long {
        var value = 0L
        for (index in offset until offset + count) value = (value shl 8) or (data[index].toLong() and 0xFF)
        return value
    }

    private companion object {
        const val DEFAULT_PLACES = 600
        const val FILE_HEADER = 9
        const val TAG_HEADER = 11
        const val SIZE_FIELD = 4

        const val AUDIO = 8
        const val VIDEO = 9
        const val SCRIPT = 18
        val TYPES = setOf(AUDIO, VIDEO, SCRIPT)

        const val KEY_FRAME = 1
        const val CODEC_AVC = 7
        const val CODEC_AAC = 10
        const val AVC_PICTURE = 1

        /** Länge des Namens, Name und die Kennung für eine Zahl. */
        val DURATION_KEY = byteArrayOf(0, 8) + "duration".toByteArray(Charsets.US_ASCII) + byteArrayOf(0)

        const val MAX_LEAD = 200
        const val MAX_SCRIPT = 256 * 1024
        const val CHUNK = 64 * 1024
        const val MAX_SCAN = 8L * 1024 * 1024

        /** So weit wird vom Ende aus nach dem letzten Tag gesucht, erst nah, dann weiter. */
        val TAILS = longArrayOf(1L shl 20, 8L shl 20, 32L shl 20)
    }
}
