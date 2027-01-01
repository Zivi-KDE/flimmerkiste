package de.zivi.flimmerkiste.player

enum class ContainerKind { MP4, FRAGMENTED_MP4, MATROSKA, MPEG_TS, FLV, AVI, UNKNOWN }

/** Zahl der Boxen in einer MP4-Datei. [isComplete] ist false, wenn nicht die ganze Datei gelesen wurde. */
data class BoxCounts(val moof: Int, val sidx: Int, val mfra: Int, val isComplete: Boolean)

/** Was wirklich in einer Datei steckt. Enthält bewusst weder Namen noch Pfad. */
class FileFacts(
    val kind: ContainerKind,
    /** Die ersten 16 Bytes in Hex. */
    val head: String,
    val size: Long,
    /** Nur bei MP4. */
    val boxes: BoxCounts?,
)

/**
 * Erkennt das Format einer Datei an ihren ersten Bytes. Auf die Endung ist kein Verlass.
 *
 * @param shouldStop beendet das Zählen der Boxen vorzeitig
 */
class FileInspector(
    private val source: ByteSource,
    private val shouldStop: () -> Boolean = { false },
) {
    fun inspect(): FileFacts {
        val head = source.read(0, HEAD)
        var kind = kindOf(head)
        var counts: BoxCounts? = null
        if (kind == ContainerKind.MP4) {
            val boxes = Mp4Boxes(WindowSource(source), shouldStop)
            val found = HashMap<String, Int>()
            val isComplete = boxes.walk { box ->
                found[box.type] = (found[box.type] ?: 0) + 1
                if (box.type == "moov" && boxes.readTracks(box) != null) kind = ContainerKind.FRAGMENTED_MP4
                true
            }
            counts = BoxCounts(found["moof"] ?: 0, found["sidx"] ?: 0, found["mfra"] ?: 0, isComplete)
            if (counts.moof > 0) kind = ContainerKind.FRAGMENTED_MP4
        }
        return FileFacts(
            kind = kind,
            head = head.take(SHOWN).joinToString(" ") { "%02X".format(it) },
            size = source.size,
            boxes = counts,
        )
    }

    private fun kindOf(head: ByteArray): ContainerKind {
        val text = String(head, 0, minOf(head.size, SHOWN), Charsets.ISO_8859_1)
        return when {
            text.startsWith(EBML) -> ContainerKind.MATROSKA
            text.startsWith("FLV") -> ContainerKind.FLV
            text.startsWith("RIFF") && text.startsWith("AVI ", 8) -> ContainerKind.AVI
            text.drop(4).take(4) in MP4_TYPES -> ContainerKind.MP4
            TsPackets.isTransportStream(head) -> ContainerKind.MPEG_TS
            else -> ContainerKind.UNKNOWN
        }
    }

    private companion object {
        /** Reicht, um mehrere TS-Pakete hintereinander zu sehen. */
        const val HEAD = TsPackets.SIZE * 8
        const val SHOWN = 16
        const val EBML = "\u001A\u0045\u00DF\u00A3"
        val MP4_TYPES = setOf("ftyp", "styp", "moov", "moof", "sidx", "mdat", "free", "skip", "wide")
    }
}
