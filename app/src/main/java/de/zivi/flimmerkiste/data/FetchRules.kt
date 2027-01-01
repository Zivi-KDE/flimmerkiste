package de.zivi.flimmerkiste.data

import java.util.concurrent.TimeUnit

/** Entscheidet, wann Angaben von TMDB geholt oder ergänzt werden. */
object FetchRules {
    /** Erhöhen, wenn die Suche besser wird. Dann werden erfolglose Suchen sofort wiederholt. */
    const val SEARCH_VERSION = 1

    val MISS_RETRY_MS: Long = TimeUnit.DAYS.toMillis(14)
    val EPISODE_RETRY_MS: Long = TimeUnit.DAYS.toMillis(1)

    /**
     * Übernimmt Angaben einer Serie, deren Kennung durch ein Jahr im Dateinamen neu ist. Sonst ginge ein von Hand
     * gewählter Treffer verloren. Erfolglose Suchen zählen nicht, mit Jahr klappt es vielleicht.
     *
     * Gibt es die Serie ohne Jahr weiterhin, gehören die alten Angaben ihr allein.
     */
    fun adoptEntries(entries: Map<String, Metadata>, titles: List<MediaTitle>): Map<String, Metadata> {
        val ids = titles.mapTo(HashSet()) { it.id }
        val adopted = HashMap<String, Metadata>()
        for (title in titles) {
            if (title.kind != TitleKind.SERIES || title.year == null || title.id in entries) continue
            val idWithoutYear = title.id.substringBeforeLast('|') + "|"
            if (idWithoutYear in ids) continue
            val old = entries[idWithoutYear] ?: continue
            if (old.tmdbId != null || old.manual) adopted[title.id] = old
        }
        return if (adopted.isEmpty()) entries else entries + adopted
    }

    fun needsFetch(title: MediaTitle, metadata: Metadata?, now: Long): Boolean {
        if (metadata == null) return true
        val age = now - metadata.fetchedAt
        if (metadata.tmdbId == null) {
            return !metadata.manual && (metadata.searchVersion < SEARCH_VERSION || age > MISS_RETRY_MS)
        }
        if (title.kind == TitleKind.MOVIE) return false
        // Eine Staffel, die TMDB nicht kennt, steht mit leerer Liste da und zählt nicht als fehlend.
        if (title.episodes.any { it.season !in metadata.seasons }) return true
        if (age < EPISODE_RETRY_MS) return false
        return title.episodes.any { episode ->
            metadata.seasons[episode.season].orEmpty().none { it.number == episode.number }
        }
    }
}
