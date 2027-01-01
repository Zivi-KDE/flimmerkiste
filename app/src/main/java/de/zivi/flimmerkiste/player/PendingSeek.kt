package de.zivi.flimmerkiste.player

/** Merkt sich Sprünge, die erst möglich sind, wenn die Sprungstellen gefunden wurden. */
class PendingSeek {
    private var target: Long? = null
    private var offset = 0L

    var isEmpty = true
        private set

    /** Zehn Sekunden vor oder zurück. Mehrere zählen zusammen. */
    fun add(offsetMs: Long) {
        offset += offsetMs
        isEmpty = false
    }

    /** Eine feste Stelle, etwa von der Zeitleiste. Frühere Sprünge zählen dann nicht mehr. */
    fun set(targetMs: Long) {
        target = targetMs
        offset = 0L
        isEmpty = false
    }

    fun clear() {
        target = null
        offset = 0L
        isEmpty = true
    }

    /** Wohin es geht, wenn es ohne diese Sprünge bei [baseMs] weiterginge. */
    fun resolve(baseMs: Long, durationMs: Long?): Long =
        ((target ?: baseMs) + offset).coerceIn(0L, durationMs?.coerceAtLeast(0L) ?: Long.MAX_VALUE)
}
