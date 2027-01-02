package de.zivi.flimmerkiste.data

import de.zivi.flimmerkiste.parse.ParsedName
import kotlinx.serialization.Serializable

@Serializable
data class SubtitleFile(
    val uri: String,
    val name: String,
    /** Sprachkürzel wie "de", falls es im Dateinamen steht. */
    val language: String? = null,
    val forced: Boolean = false,
)

@Serializable
data class VideoFile(
    /** Eindeutiger Schlüssel des Dokuments: Anbieter und Dokument-ID. */
    val id: String,
    val uri: String,
    /** Der ausgewählte Ordner, über den die Datei gefunden wurde. */
    val tree: String,
    val name: String,
    /** Ordnernamen von außen nach innen. */
    val folders: List<String> = emptyList(),
    val size: Long = 0,
    val modified: Long = 0,
    val addedAt: Long = 0,
    val subtitles: List<SubtitleFile> = emptyList(),
    val parsed: ParsedName,
) {
    /**
     * Schlüssel für den Fortschritt. Er hängt nicht am Ordner, damit der Fortschritt erhalten bleibt,
     * wenn eine Datei verschoben wird oder später wiederkommt.
     */
    val progressKey: String get() = "$name|$size"
}

@Serializable
data class Library(
    val parserVersion: Int = 0,
    val files: List<VideoFile> = emptyList(),
    /** Ordner, die beim letzten Einlesen nicht erreichbar waren, etwa weil die SD-Karte fehlt. */
    val unavailableTrees: Set<String> = emptySet(),
    val scannedTrees: Set<String> = emptySet(),
)

@Serializable
data class Progress(
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val watched: Boolean = false,
    val updatedAt: Long = 0,
    /** Diese Folge ist als Nächste dran, obwohl die vorige gelöscht wurde. */
    val upNext: Boolean = false,
) {
    val isStarted: Boolean get() = positionMs > 0

    /** Anteil für Fortschrittsbalken, null wenn nichts anzuzeigen ist. */
    val fraction: Float?
        get() = when {
            positionMs > 0 && durationMs > 0 -> (positionMs.toFloat() / durationMs).coerceIn(0f, 1f)
            watched -> 1f
            else -> null
        }
}

@Serializable
data class SourceFolder(val uri: String, val name: String)

@Serializable
data class Settings(
    val folders: List<SourceFolder> = emptyList(),
    val welcomeDone: Boolean = false,
    val tmdbKey: String = "",
    val autoplayNext: Boolean = true,
    /** Beim Verlassen der App im kleinen Fenster weiterspielen. */
    val pipOnLeave: Boolean = true,
    /** Intro, Rückblick und Abspann suchen und dafür einen Knopf zeigen. */
    val skipButtons: Boolean = true,
    /** Intro und Rückblick ohne Knopfdruck überspringen. */
    val skipAlone: Boolean = false,
    /** Anhalten, solange eine App das Mikrofon benutzt. */
    val pauseOnRecording: Boolean = true,
) {
    /** Schützt davor, dass der Schlüssel über eine Textausgabe irgendwo landet. */
    override fun toString(): String = "Settings(folders=${folders.size})"
}

@Serializable
data class EpisodeInfo(
    val number: Int,
    val title: String? = null,
    val overview: String? = null,
    val stillPath: String? = null,
    val runtimeMinutes: Int? = null,
)

@Serializable
data class Metadata(
    /** null bedeutet: kein Treffer. */
    val tmdbId: Int? = null,
    val title: String? = null,
    val year: Int? = null,
    val overview: String? = null,
    val posterPath: String? = null,
    val backdropPath: String? = null,
    val runtimeMinutes: Int? = null,
    val seasons: Map<Int, List<EpisodeInfo>> = emptyMap(),
    /** Von Hand gewählt. Wird nicht automatisch ersetzt. */
    val manual: Boolean = false,
    val fetchedAt: Long = 0,
    /** Stand der Suchregeln bei einer erfolglosen Suche, siehe [FetchRules.SEARCH_VERSION]. */
    val searchVersion: Int = 0,
)

enum class TitleKind { MOVIE, SERIES }

data class Episode(
    val season: Int,
    val number: Int,
    val numberEnd: Int?,
    val title: String?,
    val file: VideoFile,
) {
    val lastNumber: Int get() = numberEnd ?: number
}

/** Ein Film oder eine Serie mit allen zugehörigen Dateien. */
data class MediaTitle(
    val id: String,
    val kind: TitleKind,
    val name: String,
    val year: Int?,
    val movieFiles: List<VideoFile> = emptyList(),
    val episodes: List<Episode> = emptyList(),
) {
    val files: List<VideoFile> = if (kind == TitleKind.MOVIE) movieFiles else episodes.map { it.file }
    val addedAt: Long = files.maxOfOrNull { it.addedAt } ?: 0
}
