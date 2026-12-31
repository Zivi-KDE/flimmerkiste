package de.zivi.flimmerkiste.data

import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

sealed interface MetadataStatus {
    data object Idle : MetadataStatus
    data class Running(val done: Int, val total: Int) : MetadataStatus
    data class Failed(val problem: TmdbProblem) : MetadataStatus
}

/** Holt Beschreibungen und Bilder von TMDB und speichert sie dauerhaft. */
class MetadataRepository(
    private val store: JsonStore<Map<String, Metadata>>,
    private val client: TmdbClient,
    /** Lädt ein Bild in den dauerhaften Bildspeicher. */
    private val saveImage: suspend (String) -> Unit,
) {
    val entries: StateFlow<Map<String, Metadata>?> = store.state

    private val mutableStatus = MutableStateFlow<MetadataStatus>(MetadataStatus.Idle)
    val status: StateFlow<MetadataStatus> = mutableStatus.asStateFlow()

    suspend fun load() {
        store.load()
    }

    /** Ergänzt fehlende Angaben. Darf jederzeit abgebrochen und neu gestartet werden. */
    suspend fun refresh(titles: List<MediaTitle>) {
        val known = store.load()
        val now = System.currentTimeMillis()
        val missing = titles.filter { needsFetch(it, known[it.id], now) }.sortedByDescending { it.addedAt }
        mutableStatus.value = MetadataStatus.Idle
        if (missing.isEmpty()) return
        try {
            missing.forEachIndexed { index, title ->
                mutableStatus.value = MetadataStatus.Running(index, missing.size)
                try {
                    fetch(title, known[title.id])
                } catch (e: TmdbException) {
                    // Ein einzelner Aussetzer hält den Rest nicht auf.
                    if (e.problem != TmdbProblem.SERVER) throw e
                }
                if (index % SAVE_EVERY == SAVE_EVERY - 1) store.flush()
            }
            mutableStatus.value = MetadataStatus.Idle
        } catch (e: TmdbException) {
            mutableStatus.value =
                if (e.problem == TmdbProblem.NO_KEY) MetadataStatus.Idle else MetadataStatus.Failed(e.problem)
        } finally {
            store.flush()
        }
    }

    suspend fun search(kind: TitleKind, query: String): List<TmdbHit> =
        client.search(kind, query, null).distinctBy { it.id }

    /** Übernimmt einen von Hand gewählten Treffer. */
    suspend fun choose(title: MediaTitle, tmdbId: Int) {
        val metadata = loadDetails(title, tmdbId)?.copy(manual = true) ?: throw TmdbException(TmdbProblem.SERVER)
        store.update { it + (title.id to metadata) }
        saveImages(metadata)
    }

    /** Entfernt den Treffer dauerhaft. Danach erscheint wieder die eigene Kachel. */
    suspend fun chooseNone(title: MediaTitle) {
        store.update { it + (title.id to Metadata(manual = true, fetchedAt = System.currentTimeMillis())) }
    }

    /** Vergisst erfolglose Suchen, damit sie noch einmal versucht werden. */
    suspend fun forgetMisses() {
        store.update { all -> all.filterValues { it.tmdbId != null || it.manual } }
    }

    private fun needsFetch(title: MediaTitle, metadata: Metadata?, now: Long): Boolean {
        if (metadata == null) return true
        val age = now - metadata.fetchedAt
        if (metadata.tmdbId == null) return !metadata.manual && age > MISS_RETRY_MS
        if (title.kind == TitleKind.MOVIE || age < SEASON_RETRY_MS) return false
        return title.episodes.any { episode ->
            metadata.seasons[episode.season].orEmpty().none { it.number == episode.number }
        }
    }

    private suspend fun fetch(title: MediaTitle, known: Metadata?) {
        val metadata = if (known?.tmdbId != null) {
            loadDetails(title, known.tmdbId)?.copy(manual = known.manual) ?: return
        } else {
            findMatch(title)?.let { loadDetails(title, it.id) } ?: Metadata(fetchedAt = System.currentTimeMillis())
        }
        // Eine Auswahl von Hand kann inzwischen dazugekommen sein und hat Vorrang.
        store.update(save = false) { all ->
            if (all[title.id]?.manual == true && known?.manual != true) all else all + (title.id to metadata)
        }
        saveImages(metadata)
    }

    private suspend fun findMatch(title: MediaTitle): TmdbHit? {
        // Ohne erkannten Titel steht im Namen der Dateiname, und der verlässt das Gerät nicht.
        if (title.files.all { it.parsed.title.isBlank() }) return null
        if (title.year != null) {
            MatchPicker.pick(client.search(title.kind, title.name, title.year), title.name, title.year)
                ?.let { return it }
        }
        return MatchPicker.pick(client.search(title.kind, title.name, null), title.name, title.year)
    }

    private suspend fun loadDetails(title: MediaTitle, id: Int): Metadata? {
        val german = client.details(title.kind, id, TmdbClient.GERMAN) ?: return null
        val english = if (german.overview.isNullOrBlank() || german.displayTitle == null) {
            client.details(title.kind, id, TmdbClient.ENGLISH)
        } else {
            null
        }
        val seasons = if (title.kind == TitleKind.SERIES) loadSeasons(title, id) else emptyMap()
        return Metadata(
            tmdbId = id,
            title = german.displayTitle ?: english?.displayTitle,
            year = german.year,
            overview = german.overview.orNull() ?: english?.overview.orNull(),
            posterPath = german.posterPath ?: english?.posterPath,
            backdropPath = german.backdropPath ?: english?.backdropPath,
            genres = german.genres.mapNotNull { it.name.orNull() },
            runtimeMinutes = (german.runtime ?: german.episodeRunTime.firstOrNull())?.takeIf { it > 0 },
            seasons = seasons,
            fetchedAt = System.currentTimeMillis(),
        )
    }

    private suspend fun loadSeasons(title: MediaTitle, id: Int): Map<Int, List<EpisodeInfo>> {
        val result = LinkedHashMap<Int, List<EpisodeInfo>>()
        for ((season, local) in title.episodes.groupBy { it.season }) {
            val german = client.season(id, season, TmdbClient.GERMAN)?.episodes ?: continue
            val numbers = local.map { it.number }.toSet()
            val needsEnglish = german.any { it.number in numbers && it.overview.isNullOrBlank() }
            val english = if (needsEnglish) {
                client.season(id, season, TmdbClient.ENGLISH)?.episodes.orEmpty().associateBy { it.number }
            } else {
                emptyMap()
            }
            result[season] = german.map { episode ->
                val fallback = english[episode.number]
                EpisodeInfo(
                    number = episode.number,
                    title = episode.name.orNull() ?: fallback?.name.orNull(),
                    overview = episode.overview.orNull() ?: fallback?.overview.orNull(),
                    stillPath = episode.stillPath ?: fallback?.stillPath,
                    runtimeMinutes = episode.runtime?.takeIf { it > 0 },
                )
            }
        }
        return result
    }

    private suspend fun saveImages(metadata: Metadata) {
        listOfNotNull(TmdbImages.poster(metadata.posterPath), TmdbImages.backdrop(metadata.backdropPath))
            .forEach { saveImage(it) }
    }

    private fun String?.orNull(): String? = this?.takeIf { it.isNotBlank() }

    private companion object {
        const val SAVE_EVERY = 15
        val MISS_RETRY_MS: Long = TimeUnit.DAYS.toMillis(14)
        val SEASON_RETRY_MS: Long = TimeUnit.DAYS.toMillis(1)
    }
}
