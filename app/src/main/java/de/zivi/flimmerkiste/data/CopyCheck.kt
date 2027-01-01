package de.zivi.flimmerkiste.data

import java.util.Locale

/** Erkennt Dateien, die gerade noch kopiert oder geladen werden. */
object CopyCheck {
    /** Stand einer noch wachsenden Datei. [since] ist der Zeitpunkt, seit dem er sich nicht geändert hat. */
    data class Pending(val size: Long, val modified: Long, val since: Long)

    /** Frisch geänderte Dateien zeigt die App erst, wenn ein zweiter Durchlauf sie unverändert vorfindet. */
    const val FRESH_MS = 2 * 60 * 1000L
    const val MIN_STABLE_MS = 5_000L

    /** So lange darf ein Download stocken, bevor die App nicht mehr auf ihn wartet. */
    const val GROWING_MS = 10 * 60 * 1000L

    private val MARKERS = listOf("part", "crdownload", "tmp", "temp", "partial", "download", "opdownload", "aria2")

    // "part" fehlt hier, weil es auch am Ende eines Titels stehen kann.
    private val INNER_MARKERS = setOf("crdownload", "tmp", "temp", "partial")

    /**
     * Liefert null, wenn die Datei fertig ist, sonst den Stand für den nächsten Durchlauf.
     *
     * @param knownSize Größe der schon angezeigten Datei, null bei neuen Dateien
     */
    fun check(size: Long, modified: Long, knownSize: Long?, pending: Pending?, now: Long): Pending? {
        if (pending != null) {
            val isSame = pending.size == size && pending.modified == modified
            if (!isSame) return Pending(size, modified, now)
            return if (now - pending.since >= MIN_STABLE_MS) null else pending
        }
        val isFinished = if (knownSize != null) knownSize == size else modified <= now - FRESH_MS
        return if (isFinished) null else Pending(size, modified, now)
    }

    /**
     * Ob an einer übergangenen Datei noch geschrieben wird, sodass sich baldiges Nachsehen lohnt. Ein liegen
     * gebliebener Rest eines alten Downloads zählt nicht, sonst läse die App die Ordner endlos neu ein.
     */
    fun isStillGrowing(modified: Long, now: Long): Boolean = modified in now - GROWING_MS..now + GROWING_MS

    /** Zum Beispiel "Film.mp4.part", auch wenn es "Film.mp4" daneben noch nicht gibt. */
    fun isPartialVideo(name: String, videoExtensions: Collection<String>): Boolean {
        val lower = name.lowercase(Locale.ROOT)
        return lower.substringAfterLast('.', "") in MARKERS &&
            lower.substringBeforeLast('.').substringAfterLast('.', "") in videoExtensions
    }

    /** Zum Beispiel "Film.tmp.mp4" oder "Film.mp4" neben "Film.mp4.part". */
    fun hasPartialName(name: String, siblings: Set<String>): Boolean {
        val lower = name.lowercase(Locale.ROOT)
        val inner = lower.substringBeforeLast('.').substringAfterLast('.', "")
        return inner in INNER_MARKERS || MARKERS.any { "$lower.$it" in siblings }
    }
}
