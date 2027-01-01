package de.zivi.flimmerkiste.data

import de.zivi.flimmerkiste.parse.TitleKeys
import kotlin.math.abs

/** Wählt aus den Suchergebnissen von TMDB den wahrscheinlichsten Treffer. */
object MatchPicker {
    private const val MIN_SIMILARITY = 0.5

    fun pick(hits: List<TmdbHit>, name: String, year: Int?): TmdbHit? {
        val wanted = TitleKeys.normalize(name)
        return hits.withIndex()
            .mapNotNull { (index, hit) ->
                val similarity = hit.allTitles.maxOfOrNull { similarity(wanted, TitleKeys.normalize(it)) } ?: 0.0
                val yearFits = year != null && hit.year == year
                // Ein fremdsprachiger Titel darf abweichen, wenn er ganz oben steht und das Jahr stimmt.
                if (similarity < MIN_SIMILARITY && !(yearFits && index == 0)) return@mapNotNull null
                hit to similarity * 10 + yearScore(year, hit.year) - index * 0.2
            }
            .maxByOrNull { it.second }
            ?.first
    }

    /** Der Titel ohne den Teil nach dem letzten " - " oder null, wenn es keinen gibt. */
    fun shortened(name: String): String? {
        val cut = name.lastIndexOf(" - ")
        if (cut <= 0) return null
        return name.substring(0, cut).trim().takeIf { TitleKeys.normalize(it).isNotEmpty() }
    }

    /**
     * Wählt nach einer Suche mit gekürztem Titel. Hier passt schnell ein fremder Film, deshalb muss der Treffer
     * zum vollen Titel passen oder der kurze Titel samt Jahr stimmen. Nummern wie in "Teil 2" müssen gleich sein.
     */
    fun pickShortened(hits: List<TmdbHit>, name: String, short: String, year: Int?): TmdbHit? {
        val wanted = TitleKeys.normalize(name)
        val wantedShort = TitleKeys.normalize(short)
        val fitting = hits.filter { hit ->
            val yearFits = year != null && hit.year == year
            hit.allTitles.map(TitleKeys::normalize).any { title ->
                numbers(title) == numbers(wanted) &&
                    (similarity(wanted, title) >= MIN_SIMILARITY || (yearFits && title == wantedShort))
            }
        }
        return pick(fitting, short, year)
    }

    private fun numbers(title: String): Set<String> =
        title.split(' ').filter { word -> word.isNotEmpty() && word.all { it.isDigit() } }.toSet()

    private fun yearScore(wanted: Int?, found: Int?): Double = when {
        wanted == null || found == null -> 0.0
        wanted == found -> 4.0
        abs(wanted - found) == 1 -> 2.0
        else -> -4.0
    }

    /** Anteil gemeinsamer Wörter, 1.0 bei gleichen Titeln. */
    private fun similarity(a: String, b: String): Double {
        if (a.isEmpty() || b.isEmpty()) return 0.0
        if (a == b) return 1.0
        val first = a.split(' ').toSet()
        val second = b.split(' ').toSet()
        return 0.95 * first.intersect(second).size / maxOf(first.size, second.size)
    }
}
