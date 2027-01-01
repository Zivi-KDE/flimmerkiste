package de.zivi.flimmerkiste.player

/** Liest Teile einer Datei. Hält den Index frei von Android, damit er sich direkt testen lässt. */
interface ByteSource {
    val size: Long

    /** Liefert [count] Bytes ab [position]. Am Dateiende sind es weniger, dahinter keine. */
    fun read(position: Long, count: Int): ByteArray
}

/**
 * Sprungstellen einer Datei, nach Zeit und Position aufsteigend. Enthält mindestens einen Eintrag.
 *
 * [durationUs] ist null, wenn sich die Dauer nicht zuverlässig bestimmen ließ.
 */
class SeekIndex(val timesUs: LongArray, val positions: LongArray, val durationUs: Long?) {
    val size: Int get() = timesUs.size

    /** Letzte Sprungstelle, die nicht hinter [timeUs] liegt. Vor der ersten zählt die erste. */
    fun indexBefore(timeUs: Long): Int {
        val found = timesUs.binarySearch(timeUs)
        return (if (found >= 0) found else -found - 2).coerceAtLeast(0)
    }
}

/**
 * Baut Sprungstellen für MKV- und WebM-Dateien ohne Cues, wie sie beim Schreiben als Stream entstehen.
 *
 * Gelesen wird nur an gleichmäßig verteilten Stellen. Dort wird nach dem Anfang eines Clusters gesucht.
 *
 * @param places Anzahl der Stellen, an denen gesucht wird
 * @param isForced beachtet vorhandene Cues nicht. Für Dateien, deren Cues leer oder ohne Dauer nutzlos sind.
 * @param shouldStop beendet die Suche vorzeitig. Was bis dahin gefunden wurde, zählt trotzdem.
 */
class MatroskaIndexer(
    private val source: ByteSource,
    private val places: Int = DEFAULT_PLACES,
    private val isForced: Boolean = false,
    private val shouldStop: () -> Boolean = { false },
) {
    /** [length] ist bei unbekannter Länge [UNKNOWN]. */
    private class Element(val id: Long, val contentStart: Long, val length: Long) {
        val isUnknown: Boolean get() = length == UNKNOWN
        val end: Long get() = contentStart + length
    }

    private class Cluster(val position: Long, val timeUs: Long, val element: Element)

    private class Layout(val firstCluster: Long, val scale: Long, val hasCues: Boolean)

    /** Liefert null, wenn es keine MKV-Datei ist, Cues vorhanden sind oder sich zu wenig finden lässt. */
    fun build(): SeekIndex? {
        val layout = readLayout() ?: return null
        if (layout.hasCues && !isForced) return null
        val first = parseCluster(layout.firstCluster, layout.scale) ?: return null
        val last = findLastCluster(layout)

        val found = ArrayList<Cluster>()
        found += first
        if (last != null) found += last
        found += probe(layout)
        val clusters = rising(found.distinctBy { it.position }.sortedBy { it.position })
        if (clusters.size < 2) return null

        val end = clusters.last()
        val durationUs = if (last != null && end.position == last.position) {
            lastBlockTime(end, layout.scale)
        } else {
            extrapolate(clusters.first(), end)
        }
        return SeekIndex(
            timesUs = LongArray(clusters.size) { clusters[it].timeUs },
            positions = LongArray(clusters.size) { clusters[it].position },
            durationUs = durationUs,
        )
    }

    // Aufbau der Datei

    private fun readLayout(): Layout? {
        val header = readElement(0) ?: return null
        if (header.id != ID_EBML || header.isUnknown) return null
        val segment = readElement(header.end) ?: return null
        if (segment.id != ID_SEGMENT) return null

        var scale = DEFAULT_SCALE
        var hasCues = false
        var position = segment.contentStart
        for (count in 0 until MAX_TOP_LEVEL) {
            val element = readElement(position) ?: return null
            when (element.id) {
                ID_CLUSTER -> return Layout(position, scale, hasCues)
                ID_CUES -> if (element.length != 0L) hasCues = true
                ID_SEEK_HEAD -> if (pointsToCues(element, segment.contentStart)) hasCues = true
                ID_INFO -> scale = readScale(element)
            }
            if (element.isUnknown) return null
            position = element.end
        }
        return null
    }

    /** Ein Verweis zählt nur, wenn dort wirklich Cues stehen. Bei abgeschnittenen Dateien fehlen sie. */
    private fun pointsToCues(seekHead: Element, segmentStart: Long): Boolean {
        for (seek in childrenOf(seekHead)) {
            if (seek.id != ID_SEEK) continue
            val parts = childrenOf(seek)
            val target = parts.firstOrNull { it.id == ID_SEEK_ID }?.let(::readUnsigned)
            val offset = parts.firstOrNull { it.id == ID_SEEK_POSITION }?.let(::readUnsigned)
            if (target != ID_CUES || offset == null || offset > source.size) continue
            val cues = readElement(segmentStart + offset)
            if (cues != null && cues.id == ID_CUES && cues.length != 0L) return true
        }
        return false
    }

    private fun readScale(info: Element): Long =
        childrenOf(info).firstOrNull { it.id == ID_TIMESTAMP_SCALE }
            ?.let(::readUnsigned)
            ?.takeIf { it in 1L..MAX_SCALE }
            ?: DEFAULT_SCALE

    private fun childrenOf(parent: Element): List<Element> {
        val result = ArrayList<Element>()
        if (parent.isUnknown) return result
        var position = parent.contentStart
        while (position < parent.end && result.size < MAX_CHILDREN) {
            val child = readElement(position) ?: break
            result += child
            if (child.isUnknown) break
            position = child.end
        }
        return result
    }

    // Suche nach Clustern

    /** Erst grob über die ganze Datei, dann immer feiner. So taugt auch ein abgebrochener Durchlauf. */
    private fun probe(layout: Layout): List<Cluster> {
        val result = ArrayList<Cluster>()
        val span = source.size - layout.firstCluster
        // Aufgerundet, damit zwischen zwei Abschnitten kein Byte ausgelassen wird.
        val limit = (span / places + 1).coerceAtMost(MAX_SCAN)
        var stride = COARSE_STRIDE
        while (stride >= 1) {
            for (place in stride until places step stride) {
                if (stride != COARSE_STRIDE && place % (stride * 2) == 0) continue
                if (shouldStop()) return result
                val from = layout.firstCluster + span * place / places
                findCluster(from, minOf(from + limit, source.size), layout.scale)?.let { result += it }
            }
            stride /= 2
        }
        return result
    }

    private fun findCluster(from: Long, until: Long, scale: Long): Cluster? {
        var position = from
        while (position < until && !shouldStop()) {
            // Die Kennung kann über die Grenze zweier Stücke reichen.
            val wanted = minOf(CHUNK, until - position).toInt() + CLUSTER_ID.size - 1
            val bytes = source.read(position, wanted)
            for (offset in 0..bytes.size - CLUSTER_ID.size) {
                if (isClusterId(bytes, offset)) parseCluster(position + offset, scale)?.let { return it }
            }
            if (bytes.size < wanted) return null
            position += wanted - (CLUSTER_ID.size - 1)
        }
        return null
    }

    private fun findLastCluster(layout: Layout): Cluster? {
        val lowest = maxOf(layout.firstCluster, source.size - MAX_TAIL)
        var end = source.size
        while (end > lowest && !shouldStop()) {
            val start = maxOf(lowest, end - CHUNK)
            val bytes = source.read(start, (end - start).toInt() + CLUSTER_ID.size - 1)
            for (offset in bytes.size - CLUSTER_ID.size downTo 0) {
                if (isClusterId(bytes, offset)) parseCluster(start + offset, layout.scale)?.let { return it }
            }
            end = start
        }
        return null
    }

    private fun isClusterId(bytes: ByteArray, offset: Int): Boolean =
        bytes[offset] == CLUSTER_ID[0] && bytes[offset + 1] == CLUSTER_ID[1] &&
            bytes[offset + 2] == CLUSTER_ID[2] && bytes[offset + 3] == CLUSTER_ID[3]

    /** Liefert null, wenn an [position] nur zufällig dieselben Bytes stehen. */
    private fun parseCluster(position: Long, scale: Long): Cluster? {
        val cluster = readElement(position) ?: return null
        if (cluster.id != ID_CLUSTER) return null
        var child = cluster.contentStart
        for (count in 0 until MAX_BEFORE_TIMESTAMP) {
            val element = readElement(child) ?: return null
            when (element.id) {
                ID_TIMESTAMP -> {
                    val ticks = readUnsigned(element) ?: return null
                    if (ticks > MAX_TIME_US * 1000 / scale || !endsPlausibly(cluster)) return null
                    return Cluster(position, ticks * scale / 1000, cluster)
                }
                ID_VOID, ID_CRC -> if (element.isUnknown) return null
                else -> return null
            }
            child = element.end
        }
        return null
    }

    /** Hinter einem Cluster bekannter Länge beginnt das nächste große Element oder die Datei endet. */
    private fun endsPlausibly(cluster: Element): Boolean {
        if (cluster.isUnknown || cluster.end > source.size - CLUSTER_ID.size) return true
        return readElement(cluster.end)?.id in TOP_LEVEL_IDS
    }

    /** Längste Folge mit steigenden Zeiten. Ein einzelner falscher Fund verdrängt so keine richtigen. */
    private fun rising(clusters: List<Cluster>): List<Cluster> {
        if (clusters.isEmpty()) return clusters
        val lengths = IntArray(clusters.size) { 1 }
        val previous = IntArray(clusters.size) { -1 }
        var best = 0
        for (i in clusters.indices) {
            for (j in 0 until i) {
                if (clusters[j].timeUs < clusters[i].timeUs && lengths[j] + 1 > lengths[i]) {
                    lengths[i] = lengths[j] + 1
                    previous[i] = j
                }
            }
            if (lengths[i] >= lengths[best]) best = i
        }
        val result = ArrayList<Cluster>()
        var current = best
        while (current >= 0) {
            result += clusters[current]
            current = previous[current]
        }
        return result.asReversed().toList()
    }

    // Dauer

    /** Zeit des spätesten Bildes oder Tons im letzten Cluster. */
    private fun lastBlockTime(cluster: Cluster, scale: Long): Long {
        val element = cluster.element
        val end = if (element.isUnknown) source.size else minOf(element.end, source.size)
        var latest = 0L
        var position = element.contentStart
        for (count in 0 until MAX_BLOCKS) {
            if (position >= end) break
            val child = readElement(position) ?: break
            if (child.isUnknown || child.id in LARGE_IDS) break
            val block = when (child.id) {
                ID_SIMPLE_BLOCK -> child
                ID_BLOCK_GROUP -> readElement(child.contentStart)?.takeIf { it.id == ID_BLOCK }
                else -> null
            }
            if (block != null) latest = maxOf(latest, blockOffset(block))
            position = child.end
        }
        return cluster.timeUs + latest * scale / 1000
    }

    /** Ein Block beginnt mit der Spurnummer, dann folgt der Abstand zum Cluster in zwei Bytes. */
    private fun blockOffset(block: Element): Long {
        val bytes = source.read(block.contentStart, 10)
        if (bytes.isEmpty()) return 0
        val track = vintLength(bytes[0].unsigned())
        if (bytes.size < track + 2) return 0
        return (bytes[track].unsigned() shl 8 or bytes[track + 1].unsigned()).toShort().toLong()
    }

    private fun extrapolate(first: Cluster, last: Cluster): Long {
        val rate = (last.timeUs - first.timeUs).toDouble() / (last.position - first.position)
        return last.timeUs + ((source.size - last.position) * rate).toLong()
    }

    // EBML

    private fun readElement(position: Long): Element? {
        val bytes = source.read(position, MAX_HEAD)
        if (bytes.isEmpty()) return null
        val idLength = vintLength(bytes[0].unsigned())
        if (idLength > 4 || bytes.size <= idLength) return null
        var id = 0L
        for (i in 0 until idLength) id = (id shl 8) or bytes[i].unsigned().toLong()

        val first = bytes[idLength].unsigned()
        val sizeLength = vintLength(first)
        if (sizeLength > 8 || bytes.size < idLength + sizeLength) return null
        val mask = 0xFF shr sizeLength
        var length = (first and mask).toLong()
        // Sind alle Wertbits gesetzt, ist die Länge unbekannt.
        var allOnes = (first and mask) == mask
        for (i in 1 until sizeLength) {
            val next = bytes[idLength + i].unsigned()
            length = (length shl 8) or next.toLong()
            if (next != 0xFF) allOnes = false
        }
        return Element(id, position + idLength + sizeLength, if (allOnes) UNKNOWN else length)
    }

    private fun readUnsigned(element: Element): Long? {
        if (element.length !in 1L..8L) return null
        val bytes = source.read(element.contentStart, element.length.toInt())
        if (bytes.size < element.length) return null
        var value = 0L
        for (byte in bytes) value = (value shl 8) or byte.unsigned().toLong()
        return value.takeIf { it >= 0 }
    }

    /** Länge einer Zahl mit variabler Länge. Bei einem ungültigen ersten Byte 9. */
    private fun vintLength(first: Int): Int = Integer.numberOfLeadingZeros(first) - 23

    private fun Byte.unsigned(): Int = toInt() and 0xFF

    private companion object {
        const val DEFAULT_PLACES = 200
        const val COARSE_STRIDE = 16
        const val UNKNOWN = -1L

        const val MAX_HEAD = 12
        const val MAX_TOP_LEVEL = 1_000
        const val MAX_CHILDREN = 1_000
        const val MAX_BEFORE_TIMESTAMP = 4
        const val MAX_BLOCKS = 20_000
        const val CHUNK = 128L * 1024
        const val MAX_SCAN = 8L * 1024 * 1024
        const val MAX_TAIL = 32L * 1024 * 1024

        const val DEFAULT_SCALE = 1_000_000L
        const val MAX_SCALE = 1_000_000_000L
        const val MAX_TIME_US = 30L * 24 * 3600 * 1_000_000

        const val ID_EBML = 0x1A45DFA3L
        const val ID_SEGMENT = 0x18538067L
        const val ID_SEEK_HEAD = 0x114D9B74L
        const val ID_SEEK = 0x4DBBL
        const val ID_SEEK_ID = 0x53ABL
        const val ID_SEEK_POSITION = 0x53ACL
        const val ID_INFO = 0x1549A966L
        const val ID_TIMESTAMP_SCALE = 0x2AD7B1L
        const val ID_CLUSTER = 0x1F43B675L
        const val ID_TIMESTAMP = 0xE7L
        const val ID_SIMPLE_BLOCK = 0xA3L
        const val ID_BLOCK_GROUP = 0xA0L
        const val ID_BLOCK = 0xA1L
        const val ID_CUES = 0x1C53BB6BL
        const val ID_VOID = 0xECL
        const val ID_CRC = 0xBFL

        /** Elemente direkt unter dem Segment: dazu Tracks, Chapters, Attachments und Tags. */
        val LARGE_IDS = setOf(
            ID_CLUSTER, ID_CUES, ID_SEEK_HEAD, ID_INFO, ID_SEGMENT, ID_EBML,
            0x1654AE6BL, 0x1043A770L, 0x1941A469L, 0x1254C367L,
        )
        val TOP_LEVEL_IDS = LARGE_IDS + setOf(ID_VOID, ID_CRC)
        val CLUSTER_ID = byteArrayOf(0x1F, 0x43, 0xB6.toByte(), 0x75)
    }
}
