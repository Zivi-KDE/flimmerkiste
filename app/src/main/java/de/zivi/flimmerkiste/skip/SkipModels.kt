package de.zivi.flimmerkiste.skip

import kotlinx.serialization.Serializable

/** Was sich überspringen lässt. */
@Serializable
enum class SkipKind { RECAP, INTRO, CREDITS, PREVIEW }

/** Woher eine Stelle bekannt ist. Die Reihenfolge ist der Vorrang. [PICTURE] erkennt nur den Abspann. */
enum class SkipSource { HAND, CHAPTER, SOUND, PICTURE }

/** Eine Stelle, für die der Player einen Knopf zeigt. */
data class SkipSegment(
    val kind: SkipKind,
    val startMs: Long,
    val endMs: Long,
    val source: SkipSource,
    /** Danach kommt nichts mehr, höchstens ein paar Sekunden. */
    val reachesEnd: Boolean = false,
)

/** Von Hand gesetzt. Fehlt das Ende, ist die Stelle noch nicht fertig. [off] heißt: Hier gibt es nichts zu überspringen. */
@Serializable
data class SkipMark(val startMs: Long? = null, val endMs: Long? = null, val off: Boolean = false)

/** Regeln rund um den Knopf. Reines Kotlin. */
object SkipRules {
    const val MIN_MARK_MS = 2_000L

    /** So lange vor dem Ende verschwindet der Knopf. Ein Sprung würde sich nicht mehr lohnen. */
    private const val LAST_MS = 1_500L

    /** So lange steht der Knopf von selbst da. Danach erscheint er mit der übrigen Bedienung. */
    const val SHOWN_MS = 12_000L

    /** Bleibt nach dem Abspann weniger übrig, geht es gleich zur nächsten Folge. */
    const val REST_MS = 8_000L

    /** Fügt alle Funde zusammen. Je Art zählt nur die beste Quelle, und [marks] können eine Art ganz abschalten. */
    fun merge(
        marks: Map<SkipKind, SkipMark>,
        chapters: List<SkipSegment>,
        sound: List<SkipSegment>,
        durationMs: Long,
    ): List<SkipSegment> = SkipKind.entries.flatMap { kind ->
        val mark = marks[kind]
        val start = mark?.startMs
        val end = mark?.endMs
        when {
            mark?.off == true -> emptyList()
            start != null && end != null && end - start >= MIN_MARK_MS ->
                listOf(SkipSegment(kind, start, end, SkipSource.HAND))
            else -> chapters.filter { it.kind == kind }.ifEmpty { sound.filter { it.kind == kind } }
        }
    }.map { segment ->
        if (durationMs <= 0) {
            segment
        } else {
            val end = minOf(segment.endMs, durationMs)
            segment.copy(endMs = end, reachesEnd = segment.kind == SkipKind.CREDITS && durationMs - end <= REST_MS)
        }
    }.filter { it.endMs - it.startMs >= MIN_MARK_MS }.sortedBy { it.startMs }

    /** Die Stelle, an der die Wiedergabe gerade ist. */
    fun active(segments: List<SkipSegment>, positionMs: Long): SkipSegment? =
        segments.firstOrNull { positionMs >= it.startMs && positionMs < it.endMs - LAST_MS }

    /**
     * Ob der Knopf etwas bewirkt. Ohne nächste Folge würde ein Sprung ans Ende nur den Player schließen.
     *
     * @param canSeek ob die Datei sich springen lässt
     */
    fun isUseful(segment: SkipSegment, canSeek: Boolean, hasNext: Boolean): Boolean =
        if (segment.reachesEnd) hasNext else canSeek

    /** Ob die App von selbst springt. Nie beim Abspann: Dort soll niemand etwas verpassen. */
    fun skipsAlone(segment: SkipSegment): Boolean = segment.kind == SkipKind.INTRO || segment.kind == SkipKind.RECAP

    /** Setzt Anfang oder Ende von Hand. Passen beide nicht zusammen, zählt nur die neue Angabe. */
    fun mark(kind: SkipKind, old: SkipMark?, positionMs: Long, isStart: Boolean, durationMs: Long): SkipMark {
        val base = old?.takeIf { !it.off } ?: SkipMark()
        val new = if (isStart) base.copy(startMs = positionMs) else base.copy(endMs = positionMs)
        val start = new.startMs
        val end = new.endMs
        if (start != null && end != null && end - start < MIN_MARK_MS) {
            return if (isStart) SkipMark(startMs = positionMs) else SkipMark(endMs = positionMs)
        }
        val isAtStart = kind == SkipKind.INTRO || kind == SkipKind.RECAP
        return when {
            // Wer vorn nur das Ende setzt, meint: vom Anfang der Datei bis hier. Hinten ist es umgekehrt.
            isAtStart && start == null && end != null && end >= MIN_MARK_MS -> new.copy(startMs = 0L)
            !isAtStart && end == null && start != null && durationMs - start >= MIN_MARK_MS -> new.copy(endMs = durationMs)
            else -> new
        }
    }
}
