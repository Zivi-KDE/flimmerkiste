package de.zivi.flimmerkiste.skip

/** Anteil dunkler und heller Bildpunkte zu einem Zeitpunkt, je von 0 bis 1. */
class FrameLook(val timeMs: Long, val dark: Float, val bright: Float)

/** Erkennt einen Abspann an heller Schrift auf dunklem Grund. Reines Kotlin. */
object PictureCredits {
    private const val STEP_MS = 6_000L
    private const val MAX_MS = 8 * 60_000L
    private const val MIN_MS = 24_000L
    private const val MIN_DARK = 0.82f
    private const val MIN_BRIGHT = 0.002f
    private const val MAX_BRIGHT = 0.14f

    /** So viele Bilder dürfen nicht passen, etwa ein Logo ganz am Schluss. */
    private const val MAX_MISSES = 0.1

    /** Zeitpunkte im letzten Sechstel, höchstens acht Minuten. */
    fun times(durationMs: Long): List<Long> {
        val start = maxOf(durationMs - MAX_MS, durationMs * 5 / 6)
        return (start until durationMs - 1_000L step STEP_MS).toList()
    }

    /** Der Abspann muss bis zum Schluss reichen, sonst wäre es nur eine dunkle Szene. */
    fun find(looks: List<FrameLook>, durationMs: Long): SkipSegment? {
        if (looks.isEmpty() || durationMs <= 0) return null
        var misses = 0
        var texts = 0
        var best = -1
        for (index in looks.indices.reversed()) {
            val look = looks[index]
            val isDark = look.dark >= MIN_DARK && look.bright <= MAX_BRIGHT
            if (!isDark) misses++
            if (isDark && look.bright >= MIN_BRIGHT) texts++
            val count = looks.size - index
            // Ein einzelnes unpassendes Bild am Schluss ist erlaubt, danach zählt der Anteil.
            if (misses > maxOf(1.0, count * MAX_MISSES)) break
            if (isDark && texts * 2 >= count) best = index
        }
        if (best < 0) return null
        val start = looks[best].timeMs
        return if (durationMs - start < MIN_MS) null else SkipSegment(SkipKind.CREDITS, start, durationMs, SkipSource.PICTURE)
    }
}
