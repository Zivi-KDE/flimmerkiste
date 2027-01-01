package de.zivi.flimmerkiste.data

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
        val known = store.update { FetchRules.adoptEntries(it, titles) }
        val now = System.currentTimeMillis()
        val missing = titles.filter { FetchRules.needsFetch(it, known[it.id], now) }.sortedByDescending { it.addedAt }
        mutableStatus.value = MetadataStatus.Idle
        if (missing.isEmpty()) return
        var hasSkipped = false
        try {
            missing.forEachIndexed { index, title ->
                mutableStatus.value = MetadataStatus.Running(index, missing.size)
                try {
                    fetch(title, known[title.id])
                } catch (e: TmdbException) {
                    // Ein einzelner Aussetzer hält den Rest nicht auf.
                    if (e.problem != TmdbProblem.SERVER) throw e
                    hasSkipped = true
                }
                if (index % SAVE_EVERY == SAVE_EVERY - 1) store.flush()
            }
            // Die Meldung ist sichtbar, und beim nächsten Öffnen der App wird das Übergangene noch einmal versucht.
            mutableStatus.value =
                if (hasSkipped) MetadataStatus.Failed(TmdbProblem.SERVER) else MetadataStatus.Idle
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

    private suspend fun fetch(title: MediaTitle, known: Metadata?) {
        val metadata = if (known?.tmdbId != null) {
            loadDetails(title, known.tmdbId, known.seasons)?.copy(manual = known.manual) ?: return
        } else {
            findMatch(title)?.let { loadDetails(title, it.id) }
                ?: Metadata(fetchedAt = System.currentTimeMillis(), searchVersion = FetchRules.SEARCH_VERSION)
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
        MatchPicker.pick(client.search(title.kind, title.name, null), title.name, title.year)?.let { return it }

        // Letzter Versuch ohne den Zusatz nach dem Bindestrich, bei Serien auch ohne Jahr.
        val short = MatchPicker.shortened(title.name) ?: return null
        val searchYear = if (title.kind == TitleKind.MOVIE) title.year else null
        return MatchPicker.pickShortened(
            hits = client.search(title.kind, short, searchYear),
            name = title.name,
            short = short,
            year = title.year,
        )
    }

    private suspend fun loadDetails(
        title: MediaTitle,
        id: Int,
        knownSeasons: Map<Int, List<EpisodeInfo>> = emptyMap(),
    ): Metadata? {
        val german = client.details(title.kind, id, TmdbClient.GERMAN) ?: return null
        val english = if (german.overview.isNullOrBlank() || german.displayTitle == null) {
            client.details(title.kind, id, TmdbClient.ENGLISH)
        } else {
            null
        }
        val seasons = if (title.kind == TitleKind.SERIES) loadSeasons(title, id, knownSeasons) else emptyMap()
        return Metadata(
            tmdbId = id,
            title = german.displayTitle ?: english?.displayTitle,
            year = german.year,
            overview = german.overview.orNull() ?: english?.overview.orNull(),
            posterPath = german.posterPath ?: english?.posterPath,
            backdropPath = german.backdropPath ?: english?.backdropPath,
            runtimeMinutes = (german.runtime ?: german.episodeRunTime.firstOrNull())?.takeIf { it > 0 },
            seasons = seasons,
            fetchedAt = System.currentTimeMillis(),
        )
    }

    private suspend fun loadSeasons(
        title: MediaTitle,
        id: Int,
        known: Map<Int, List<EpisodeInfo>>,
    ): Map<Int, List<EpisodeInfo>> {
        val result = LinkedHashMap<Int, List<EpisodeInfo>>()
        for ((season, local) in title.episodes.groupBy { it.season }) {
            val german = client.season(id, season, TmdbClient.GERMAN)?.episodes
            if (german == null) {
                // TMDB kennt die Staffel nicht. Die leere Liste verhindert, dass ständig neu gefragt wird.
                result[season] = known[season].orEmpty()
                continue
            }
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
    }
}
