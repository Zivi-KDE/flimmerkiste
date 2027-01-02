package de.zivi.flimmerkiste.skip

/**
 * Findet Stellen, die in zwei Folgen gleich klingen. Reines Kotlin.
 *
 * Beide Abdrücke werden in jedem Versatz übereinandergelegt. Gleicher Ton unterscheidet sich dabei in rund 4 von
 * 32 Bits, mit Musik darüber in 8 bis 11, fremder in 16. Alle Funktionen rechnen bis zu einigen Sekunden.
 *
 * @param shouldStop beendet die Suche vorzeitig. Das Ergebnis ist dann null.
 */
class SkipFinder(private val shouldStop: () -> Boolean = { false }) {

    /** Das Intro: die längste gemeinsame Stelle am Anfang beider Folgen. */
    fun intro(episode: AudioPrint, other: AudioPrint): SkipSegment? {
        val run = longestRun(
            a = episode.values, aFrom = 0, aTo = headOf(episode, HEAD_MS),
            b = other.values, bFrom = 0, bTo = headOf(other, HEAD_MS),
        ) ?: return null
        val length = (run.end - run.start) * FRAME_MS
        if (length !in MIN_INTRO_MS..MAX_INTRO_MS) return null
        // Stimmt fast alles überein, ist es dieselbe Folge in zwei Dateien.
        if (run.end - run.start > headOf(episode, HEAD_MS) * MAX_SAME) return null
        return segment(SkipKind.INTRO, run.start, run.end)
    }

    /** Der Abspann: die längste gemeinsame Stelle am Ende beider Folgen. Braucht zwei ganze Abdrücke. */
    fun credits(episode: AudioPrint, other: AudioPrint): SkipSegment? {
        if (!episode.isWhole || !other.isWhole) return null
        // Bei sehr kurzen Folgen dürfen sich Anfang und Ende nicht überschneiden, sonst gälte das Intro als Abspann.
        val run = longestRun(
            a = episode.values, aFrom = maxOf(episode.size - frames(TAIL_MS), episode.size / 2), aTo = episode.size,
            b = other.values, bFrom = maxOf(other.size - frames(TAIL_MS), other.size / 2), bTo = other.size,
        ) ?: return null
        if ((run.end - run.start) * FRAME_MS < MIN_CREDITS_MS) return null
        val end = if (episode.size - run.end <= frames(SkipRules.REST_MS)) episode.size + EDGE_FRAMES else run.end
        return segment(SkipKind.CREDITS, run.start, end)
    }

    /**
     * Der Rückblick: am Anfang der Folge mehrere kurze Stellen, die es in früheren Folgen schon gab.
     *
     * @param earlier Abdrücke früherer Folgen derselben Serie, am besten ganze
     * @param intro das gefundene Intro. Es kommt auch in den anderen Folgen vor und ist kein Rückblick.
     */
    fun recap(episode: AudioPrint, earlier: List<AudioPrint>, intro: SkipSegment?): SkipSegment? {
        val limit = headOf(episode, RECAP_MS)
        val introStart = intro?.let { AudioPrint.indexAt(it.startMs) } ?: Int.MAX_VALUE
        val introEnd = intro?.let { AudioPrint.indexAt(it.endMs) } ?: Int.MIN_VALUE
        val pieces = ArrayList<Run>()
        for (other in earlier) {
            val isDone = forEachOffset(0, limit, 0, other.size) { offset ->
                for (run in runs(episode.values, 0, limit, other.values, 0, other.size, offset, SHORT_GAP)) {
                    val overlap = minOf(run.end, introEnd) - maxOf(run.start, introStart)
                    if (overlap * 2 < run.end - run.start) pieces += run
                }
            }
            if (!isDone) return null
        }
        if (pieces.isEmpty()) return null
        pieces.sortBy { it.start }

        var best: Group? = null
        var group: Group? = null
        for (piece in pieces) {
            val open = group
            // Das Intro trennt: Was davor und danach passt, gehört nicht zusammen.
            val isSeparated = open != null && open.end <= introStart && piece.start >= introEnd
            if (open == null || isSeparated || piece.start - open.end > frames(RECAP_GAP_MS)) {
                group = Group(piece.start, piece.end, piece.end - piece.start, hashSetOf(piece.offset))
            } else {
                open.covered += (piece.end - maxOf(piece.start, open.end)).coerceAtLeast(0)
                open.end = maxOf(open.end, piece.end)
                open.offsets += piece.offset
            }
            if (isRecap(group) && group.covered > (best?.covered ?: 0)) best = group
        }
        val found = best ?: return null
        var start = found.start
        var end = found.end
        if (start <= frames(LEAD_MS)) start = 0
        // Zwischen Rückblick und Intro liegt oft nur eine kurze Blende.
        if (introStart in (end - frames(RECAP_GAP_MS))..(end + frames(BEFORE_INTRO_MS))) end = introStart
        val result = segment(SkipKind.RECAP, start, end)
        return if (start == 0) result.copy(startMs = 0) else result
    }

    /**
     * Sucht eine bekannte Stelle aus einer anderen Folge, etwa ein von Hand festgelegtes Intro. Sie darf kürzer
     * sein als das, was [intro] von selbst findet.
     */
    fun locate(episode: AudioPrint, other: AudioPrint, known: SkipSegment): SkipSegment? {
        val from = AudioPrint.indexAt(known.startMs)
        val to = minOf(AudioPrint.indexAt(known.endMs), other.size)
        if (to - from < SPAN) return null
        val run = longestRun(episode.values, 0, headOf(episode, HEAD_MS), other.values, from, to) ?: return null
        if (run.end - run.start < (to - from) * MIN_LOCATED) return null
        // Anfang und Ende kommen aus der bekannten Stelle, nicht aus dem ungenaueren Vergleich.
        val shiftMs = run.offset * FRAME_MS
        return SkipSegment(known.kind, (known.startMs + shiftMs).coerceAtLeast(0), known.endMs + shiftMs, SkipSource.SOUND)
    }

    /** Doppelfolgen in einer Datei haben oft ein zweites Intro in der Mitte. */
    fun secondIntro(episode: AudioPrint, intro: SkipSegment): SkipSegment? {
        val from = AudioPrint.indexAt(intro.startMs)
        val to = minOf(AudioPrint.indexAt(intro.endMs), episode.size)
        if (!episode.isWhole || to - from < SPAN) return null
        // Gefunden wurde vielleicht schon das zweite. Deshalb zählt auch der Teil davor.
        val run = listOfNotNull(
            longestRun(episode.values, 0, from, episode.values, from, to),
            longestRun(episode.values, to, episode.size, episode.values, from, to),
        ).maxByOrNull { it.end - it.start } ?: return null
        if (run.end - run.start < (to - from) * MIN_LOCATED) return null
        return segment(intro.kind, run.start, run.end)
    }

    /** Bei kurzen Folgen läge sonst auch der Abspann im Anfang und gälte als Intro. */
    private fun headOf(print: AudioPrint, ms: Long): Int =
        minOf(frames(ms), if (print.isWhole) print.size / 2 else print.size)

    private class Group(val start: Int, var end: Int, var covered: Int, val offsets: HashSet<Int>)

    /** Eine einzelne kurze Übereinstimmung ist meist nur dieselbe Musik. Zwei verschiedene sind ein Zusammenschnitt. */
    private fun isRecap(group: Group): Boolean {
        val length = group.end - group.start
        val places = group.offsets.sorted()
        // Über vielen Rückblicken liegt neue Musik oder eine Stimme. Dann passen nur einzelne Schnipsel, dafür aus vielen Szenen.
        val scenes = places.zipWithNext().count { (a, b) -> b - a > SCENE_FRAMES } + 1
        val needed = if (scenes >= MANY_SCENES) MIN_COVERED_MANY else MIN_COVERED
        if (length < frames(MIN_RECAP_MS) || group.covered < length * needed) return false
        val isMixed = places.last() - places.first() > EDGE_FRAMES
        return isMixed || group.covered >= frames(MIN_SINGLE_MS)
    }

    private class Run(val start: Int, val end: Int, val offset: Int)

    private fun longestRun(a: IntArray, aFrom: Int, aTo: Int, b: IntArray, bFrom: Int, bTo: Int): Run? {
        var best: Run? = null
        val isDone = forEachOffset(aFrom, aTo, bFrom, bTo) { offset ->
            for (run in runs(a, aFrom, aTo, b, bFrom, bTo, offset, LONG_GAP)) {
                if (run.end - run.start > (best?.let { it.end - it.start } ?: 0)) best = run
            }
        }
        return best.takeIf { isDone }
    }

    /** `a[i]` liegt über `b[i - offset]`. Liefert false nach einem Abbruch. */
    private inline fun forEachOffset(aFrom: Int, aTo: Int, bFrom: Int, bTo: Int, action: (Int) -> Unit): Boolean {
        for (offset in aFrom - bTo + SPAN..aTo - bFrom - SPAN) {
            if (offset and 0x3F == 0 && shouldStop()) return false
            action(offset)
        }
        return true
    }

    /** Alle Stellen, an denen [SPAN] Werte hintereinander im Mittel gut passen. Kurze Lücken bis [gap] zählen mit. */
    private fun runs(
        a: IntArray, aFrom: Int, aTo: Int,
        b: IntArray, bFrom: Int, bTo: Int,
        offset: Int, gap: Int,
    ): List<Run> {
        val from = maxOf(aFrom, bFrom + offset)
        val to = minOf(aTo, bTo + offset)
        if (to - from < SPAN) return emptyList()
        var sum = 0
        var result: ArrayList<Run>? = null
        var start = -1
        var end = -1
        for (i in from until to) {
            sum += distance(a[i], b[i - offset])
            if (i - from >= SPAN) sum -= distance(a[i - SPAN], b[i - SPAN - offset])
            if (i - from < SPAN - 1 || sum > SPAN * MAX_MEAN) continue
            val first = i - SPAN + 1
            if (start >= 0 && first > end + gap) {
                result = (result ?: ArrayList()).also { it += trim(a, b, start, end, offset) }
                start = -1
            }
            if (start < 0) start = first
            end = i + 1
        }
        if (start >= 0) result = (result ?: ArrayList()).also { it += trim(a, b, start, end, offset) }
        return result ?: emptyList()
    }

    /** Am Rand ragt das Fenster über die gleiche Stelle hinaus. Der Überstand wird abgeschnitten. */
    private fun trim(a: IntArray, b: IntArray, start: Int, end: Int, offset: Int): Run {
        var from = start
        var to = end
        while (to - from > SPAN && mean(a, b, from, from + EDGE_FRAMES, offset) > MAX_EDGE) from++
        while (to - from > SPAN && mean(a, b, to - EDGE_FRAMES, to, offset) > MAX_EDGE) to--
        return Run(from, to, offset)
    }

    private fun mean(a: IntArray, b: IntArray, from: Int, to: Int, offset: Int): Float {
        var sum = 0
        for (i in from until to) sum += distance(a[i], b[i - offset])
        return sum.toFloat() / (to - from)
    }

    /** Stille passt zu allem und sagt deshalb nichts aus. Sie zählt wie fremder Ton. */
    private fun distance(x: Int, y: Int): Int =
        if (x == AudioPrint.QUIET || y == AudioPrint.QUIET) UNRELATED else Integer.bitCount(x xor y)

    private fun segment(kind: SkipKind, start: Int, end: Int) =
        // Das Ende liegt im Mittel etwas zu spät. Lieber ein Rest vom Intro als ein fehlender Satz danach.
        SkipSegment(kind, AudioPrint.timeMs(start).coerceAtLeast(0), AudioPrint.timeMs(end) - END_MARGIN_MS, SkipSource.SOUND)

    companion object {
        const val FRAME_MS = AudioPrint.STEP * 1000L / AudioPrint.RATE

        /** So weit vom Anfang wird nach Intro und Rückblick gesucht. */
        const val HEAD_MS = 10 * 60_000L
        private const val RECAP_MS = 5 * 60_000L
        private const val TAIL_MS = 6 * 60_000L

        private const val MIN_INTRO_MS = 12_000L
        private const val MAX_INTRO_MS = 200_000L
        private const val MAX_SAME = 0.7
        private const val MIN_LOCATED = 0.6
        private const val MIN_CREDITS_MS = 15_000L

        private const val MIN_RECAP_MS = 12_000L
        private const val MIN_SINGLE_MS = 15_000L
        private const val MIN_COVERED = 0.35
        private const val MIN_COVERED_MANY = 0.22
        private const val MANY_SCENES = 4

        /** Ab rund vier Sekunden Abstand stammt ein Schnipsel aus einer anderen Szene. */
        private const val SCENE_FRAMES = 31
        private const val RECAP_GAP_MS = 14_000L

        /** Beginnt die erste bekannte Stelle so früh, gehört auch „Was bisher geschah“ davor dazu. */
        private const val LEAD_MS = 15_000L
        private const val BEFORE_INTRO_MS = 4_000L

        /** 24 Werte sind rund drei Sekunden. */
        private const val SPAN = 24
        private const val MAX_MEAN = 10
        private const val EDGE_FRAMES = 6
        private const val MAX_EDGE = 12f
        private const val LONG_GAP = 30
        private const val SHORT_GAP = 4
        private const val UNRELATED = 16
        private const val END_MARGIN_MS = 500L

        private fun frames(ms: Long): Int = (ms / FRAME_MS).toInt()
    }
}
