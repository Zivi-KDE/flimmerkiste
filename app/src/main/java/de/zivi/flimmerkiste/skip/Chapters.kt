package de.zivi.flimmerkiste.skip

import de.zivi.flimmerkiste.player.ByteSource

/** Ein Kapitel aus der Datei. [endMs] ist null, wenn die Datei kein Ende nennt. */
class Chapter(val title: String, val startMs: Long, val endMs: Long?)

/** Erkennt an den Namen der Kapitel, was sich überspringen lässt. */
object ChapterRules {
    private const val MIN_MS = 4_000L
    private const val MAX_MS = 5 * 60_000L
    private const val MAX_CREDITS_MS = 15 * 60_000L

    private val recap = Regex("""\brecap\b|rückblick|rueckblick|was bisher|bisher geschah|\bpreviously\b|\bzuvor\b|zusammenfassung""")
    private val preview = Regex("""vorschau|\bpreview\b|next (time|episode)|nächste folge|nächstes mal""")
    private val credits = Regex("""abspann|end ?credits|closing|\bending\b|\boutro\b|^credits$|^end credits|^ed$|end titles?""")
    private val intro = Regex("""\bintro\b|\bopening\b|vorspann|\bop\b|title sequence|main titles?|titelmelodie|\btheme\b""")

    fun segments(chapters: List<Chapter>, durationMs: Long): List<SkipSegment> {
        val sorted = chapters.sortedBy { it.startMs }
        return sorted.mapIndexedNotNull { index, chapter ->
            val kind = kindOf(chapter.title) ?: return@mapIndexedNotNull null
            val end = chapter.endMs?.takeIf { it > chapter.startMs }
                ?: sorted.drop(index + 1).firstOrNull { it.startMs > chapter.startMs }?.startMs
                ?: durationMs.takeIf { it > 0 }
                ?: return@mapIndexedNotNull null
            val length = end - chapter.startMs
            // „Opening“ heißt manchmal auch der ganze erste Akt.
            val longest = if (kind == SkipKind.CREDITS) MAX_CREDITS_MS else MAX_MS
            if (length !in MIN_MS..longest) return@mapIndexedNotNull null
            SkipSegment(kind, chapter.startMs, end, SkipSource.CHAPTER)
        }
    }

    fun kindOf(title: String): SkipKind? {
        val name = title.trim().lowercase()
        return when {
            recap.containsMatchIn(name) -> SkipKind.RECAP
            preview.containsMatchIn(name) -> SkipKind.PREVIEW
            credits.containsMatchIn(name) -> SkipKind.CREDITS
            intro.containsMatchIn(name) -> SkipKind.INTRO
            else -> null
        }
    }
}

/** Liest Kapitel aus MKV und MP4. Gelesen werden nur die Kopfdaten. */
class ChapterReader(private val source: ByteSource) {
    /** Liefert eine leere Liste, wenn es keine gibt oder das Format keine kennt. */
    fun read(): List<Chapter> {
        val head = source.read(0, 8)
        if (head.size < 8) return emptyList()
        return when {
            number(head, 0, 4) == ID_EBML -> matroska()
            String(head, 4, 4, Charsets.ISO_8859_1) in MP4_TYPES -> mp4()
            else -> emptyList()
        }
    }

    // MKV

    private class Element(val id: Long, val start: Long, val end: Long, val isOpen: Boolean)

    private fun matroska(): List<Chapter> {
        val header = element(0) ?: return emptyList()
        val segment = element(header.end)?.takeIf { it.id == ID_SEGMENT } ?: return emptyList()
        val segmentEnd = if (segment.isOpen) source.size else minOf(segment.end, source.size)
        var position = segment.start
        for (count in 0 until MAX_ELEMENTS) {
            if (position >= segmentEnd) break
            val element = element(position) ?: break
            when (element.id) {
                ID_CHAPTERS -> return editions(element)
                ID_SEEK_HEAD -> {
                    val target = seekTarget(element, segment.start)?.let(::element)
                    if (target?.id == ID_CHAPTERS) return editions(target)
                }
                // Ab hier kommen Bild und Ton. Kapitel dahinter nennt der Verweis am Anfang.
                ID_CLUSTER -> break
            }
            if (element.isOpen) break
            position = element.end
        }
        return emptyList()
    }

    private fun seekTarget(seekHead: Element, segmentStart: Long): Long? {
        for (seek in children(seekHead)) {
            val parts = children(seek)
            val id = parts.firstOrNull { it.id == ID_SEEK_ID }?.let(::unsigned) ?: continue
            val offset = parts.firstOrNull { it.id == ID_SEEK_POSITION }?.let(::unsigned) ?: continue
            if (id == ID_CHAPTERS && offset >= 0 && segmentStart + offset < source.size) return segmentStart + offset
        }
        return null
    }

    /** Eine Datei kann mehrere Fassungen der Kapitel enthalten. Es zählt die erste mit Inhalt. */
    private fun editions(chapters: Element): List<Chapter> =
        children(chapters).filter { it.id == ID_EDITION }.firstNotNullOfOrNull { edition ->
            children(edition).filter { it.id == ID_ATOM }.mapNotNull(::atom).ifEmpty { null }
        }.orEmpty()

    private fun atom(atom: Element): Chapter? {
        val parts = children(atom)
        val start = parts.firstOrNull { it.id == ID_TIME_START }?.let(::unsigned) ?: return null
        val end = parts.firstOrNull { it.id == ID_TIME_END }?.let(::unsigned)
        // Der Name kann in mehreren Sprachen dabei sein. Eine davon wird schon bekannt sein.
        val names = parts.filter { it.id == ID_DISPLAY }.mapNotNull { display ->
            children(display).firstOrNull { it.id == ID_STRING }?.let(::text)
        }
        val name = names.firstOrNull { ChapterRules.kindOf(it) != null } ?: names.firstOrNull().orEmpty()
        return Chapter(name, start / 1_000_000, end?.let { it / 1_000_000 })
    }

    private fun children(parent: Element): List<Element> {
        val result = ArrayList<Element>()
        if (parent.isOpen) return result
        var position = parent.start
        while (position < parent.end && result.size < MAX_ELEMENTS) {
            val child = element(position)?.takeIf { !it.isOpen && it.end <= parent.end } ?: break
            result += child
            position = child.end
        }
        return result
    }

    private fun element(position: Long): Element? {
        val bytes = source.read(position, 12)
        if (bytes.isEmpty()) return null
        val idLength = Integer.numberOfLeadingZeros(bytes[0].toInt() and 0xFF) - 23
        if (idLength > 4 || bytes.size <= idLength) return null
        val first = bytes[idLength].toInt() and 0xFF
        val sizeLength = Integer.numberOfLeadingZeros(first) - 23
        if (sizeLength > 8 || bytes.size < idLength + sizeLength) return null
        val mask = (1L shl 7 * sizeLength) - 1
        val length = number(bytes, idLength, sizeLength) and mask
        val start = position + idLength + sizeLength
        return Element(number(bytes, 0, idLength), start, start + length, isOpen = length == mask)
    }

    private fun unsigned(element: Element): Long? {
        val length = element.end - element.start
        if (length !in 1L..8L) return null
        val bytes = source.read(element.start, length.toInt())
        return if (bytes.size < length) null else number(bytes, 0, bytes.size).takeIf { it >= 0 }
    }

    private fun text(element: Element): String =
        String(source.read(element.start, (element.end - element.start).coerceAtMost(MAX_TEXT).toInt()), Charsets.UTF_8)

    // MP4

    private class Box(val type: String, val start: Long, val end: Long)

    /** Kapitel stehen in `moov/udta/chpl`. */
    private fun mp4(): List<Chapter> {
        val moov = box(0, source.size, "moov") ?: return emptyList()
        val data = box(moov.start, moov.end, "udta") ?: return emptyList()
        val list = box(data.start, data.end, "chpl") ?: return emptyList()
        val bytes = source.read(list.start, (list.end - list.start).coerceAtMost(MAX_LIST).toInt())
        if (bytes.size < 5) return emptyList()
        // Fassung 1 hat vor der Anzahl noch vier Bytes ohne Bedeutung.
        var position = if (bytes[0].toInt() == 1) 8 else 4
        if (position >= bytes.size) return emptyList()
        val count = bytes[position++].toInt() and 0xFF
        val result = ArrayList<Chapter>()
        for (index in 0 until count) {
            if (position + 9 > bytes.size) break
            val start = number(bytes, position, 8)
            val length = bytes[position + 8].toInt() and 0xFF
            position += 9
            if (start < 0 || position + length > bytes.size) break
            result += Chapter(String(bytes, position, length, Charsets.UTF_8), start / 10_000, null)
            position += length
        }
        return result
    }

    private fun box(from: Long, until: Long, type: String): Box? {
        var position = from
        for (count in 0 until MAX_ELEMENTS) {
            if (until - position < 8) return null
            val head = source.read(position, 16)
            if (head.size < 8) return null
            val name = String(head, 4, 4, Charsets.ISO_8859_1)
            val short = number(head, 0, 4)
            val length = when {
                short == 0L -> until - position
                short == 1L && head.size == 16 -> number(head, 8, 8)
                else -> short
            }
            if (length < 8 || length > until - position) return null
            val start = position + if (short == 1L) 16 else 8
            if (name == type) return Box(name, start, position + length)
            position += length
        }
        return null
    }

    private fun number(bytes: ByteArray, offset: Int, count: Int): Long {
        var value = 0L
        for (i in offset until offset + count) value = (value shl 8) or (bytes[i].toLong() and 0xFF)
        return value
    }

    private companion object {
        const val MAX_ELEMENTS = 2_000
        const val MAX_TEXT = 200L
        const val MAX_LIST = 128L * 1024
        val MP4_TYPES = setOf("ftyp", "moov", "mdat", "free", "skip", "wide", "styp")

        const val ID_EBML = 0x1A45DFA3L
        const val ID_SEGMENT = 0x18538067L
        const val ID_SEEK_HEAD = 0x114D9B74L
        const val ID_SEEK_ID = 0x53ABL
        const val ID_SEEK_POSITION = 0x53ACL
        const val ID_CLUSTER = 0x1F43B675L
        const val ID_CHAPTERS = 0x1043A770L
        const val ID_EDITION = 0x45B9L
        const val ID_ATOM = 0xB6L
        const val ID_TIME_START = 0x91L
        const val ID_TIME_END = 0x92L
        const val ID_DISPLAY = 0x80L
        const val ID_STRING = 0x85L
    }
}
