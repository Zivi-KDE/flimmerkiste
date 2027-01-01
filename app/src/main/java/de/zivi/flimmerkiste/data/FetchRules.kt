package de.zivi.flimmerkiste.data

import java.util.concurrent.TimeUnit

/** Entscheidet, wann Angaben von TMDB geholt oder ergänzt werden. */
object FetchRules {
    /** Erhöhen, wenn die Suche besser wird. Dann werden erfolglose Suchen sofort wiederholt. */
    const val SEARCH_VERSION = 1

    val MISS_RETRY_MS: Long = TimeUnit.DAYS.toMillis(14)
    val EPISODE_RETRY_MS: Long = TimeUnit.DAYS.toMillis(1)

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
