package de.zivi.flimmerkiste.data

import de.zivi.flimmerkiste.parse.TitleKeys

/** Fasst einzelne Dateien zu Filmen und Serien zusammen. */
object CatalogBuilder {

    private data class Key(val name: String, val year: Int?)

    fun build(files: List<VideoFile>): List<MediaTitle> {
        val (episodes, movies) = files.partition { it.parsed.isEpisode }
        return buildMovies(movies) + buildSeries(episodes)
    }

    private fun buildMovies(files: List<VideoFile>): List<MediaTitle> =
        files.groupBy { keyOf(it) }.map { (key, group) ->
            MediaTitle(
                id = "m:${key.name}|${key.year ?: ""}",
                kind = TitleKind.MOVIE,
                name = displayName(group),
                year = key.year,
                movieFiles = group.sortedBy { it.name.lowercase() },
            )
        }

    private fun buildSeries(files: List<VideoFile>): List<MediaTitle> {
        val groups = files.groupBy { keyOf(it) }
        val yearsByName = groups.keys.groupBy({ it.name }, { it.year })
        // Steht das Jahr nur bei einem Teil der Folgen, gehören trotzdem alle zusammen.
        val merged = files.groupBy { file ->
            val key = keyOf(file)
            val years = yearsByName.getValue(key.name).filterNotNull()
            if (key.year == null && years.size == 1) key.copy(year = years.single()) else key
        }
        return merged.map { (key, group) ->
            MediaTitle(
                id = "s:${key.name}|${key.year ?: ""}",
                kind = TitleKind.SERIES,
                name = displayName(group),
                year = key.year,
                episodes = group.map(::toEpisode).sortedWith(episodeOrder),
            )
        }
    }

    private fun toEpisode(file: VideoFile) = Episode(
        season = file.parsed.season ?: 1,
        number = file.parsed.episode ?: 0,
        numberEnd = file.parsed.episodeEnd,
        title = file.parsed.episodeTitle,
        file = file,
    )

    private fun keyOf(file: VideoFile): Key {
        val name = TitleKeys.normalize(file.parsed.title).ifEmpty { file.parsed.title.ifBlank { file.name } }
        return Key(name, file.parsed.year)
    }

    /** Die häufigste Schreibweise gewinnt. */
    private fun displayName(files: List<VideoFile>): String =
        files.groupingBy { it.parsed.title.ifBlank { it.name } }.eachCount().maxBy { it.value }.key

    /** Extras (Staffel 0) stehen am Ende. */
    private val episodeOrder = compareBy<Episode>(
        { if (it.season == 0) Int.MAX_VALUE else it.season },
        { it.number },
        { it.file.name },
    )
}
