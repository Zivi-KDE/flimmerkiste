package de.zivi.flimmerkiste.skip

import de.zivi.flimmerkiste.data.Episode
import de.zivi.flimmerkiste.data.MediaTitle
import de.zivi.flimmerkiste.data.Progress
import de.zivi.flimmerkiste.data.TitleKind
import de.zivi.flimmerkiste.data.VideoFile
import de.zivi.flimmerkiste.data.WatchLogic
import kotlinx.serialization.Serializable

/** Spur einer Folge, deren Tonabdruck vorliegt. Sie bleibt, wenn die Datei gelöscht wird, und hilft beim Vergleich. */
@Serializable
data class SoundTrace(val season: Int, val number: Int, val numberEnd: Int? = null, val key: String)

@Serializable
data class StoredSegment(val kind: SkipKind, val startMs: Long, val endMs: Long)

/** Fertiges Ergebnis der Suche für eine Folge. Es bleibt dauerhaft gespeichert. */
@Serializable
data class StoredSkips(
    /** Stand der Erkennung, siehe [SkipPlan.VERSION]. */
    val version: Int = 0,
    /** Womit verglichen wurde, siehe [SkipPlan.basis]. */
    val basis: String = "",
    val segments: List<StoredSegment> = emptyList(),
) {
    fun toSegments(): List<SkipSegment> = segments.map { SkipSegment(it.kind, it.startMs, it.endMs, SkipSource.SOUND) }
}

/** Eine Folge, mit der verglichen werden kann. Ist [file] null, gibt es nur noch ihren Tonabdruck. */
data class SoundSource(val season: Int, val number: Int, val numberEnd: Int?, val key: String, val file: VideoFile?)

/** Was in welcher Reihenfolge untersucht wird. Reines Kotlin. */
object SkipPlan {
    /** Erhöhen, wenn die Erkennung besser wird. Gespeicherte Ergebnisse werden dann nach und nach erneuert. */
    const val VERSION = 1

    /** So viele Folgen arbeitet die App beim Schauen voraus. */
    const val AHEAD = 3
    private const val MAX_TRACES = 200

    fun keyOf(file: VideoFile): String = "${file.progressKey}|${file.modified}"

    /** Vorhandene Folgen und dazu die, von denen nur noch der Ton bekannt ist, in der Reihenfolge der Serie. */
    fun sources(title: MediaTitle, traces: List<SoundTrace>): List<SoundSource> {
        val own = title.episodes.map { SoundSource(it.season, it.number, it.numberEnd, keyOf(it.file), it.file) }
        val keys = own.mapTo(HashSet()) { it.key }
        val places = own.mapTo(HashSet()) { it.season to it.number }
        val gone = traces.filter { it.key !in keys && (it.season to it.number) !in places }
            .map { SoundSource(it.season, it.number, it.numberEnd, it.key, null) }
        return (own + gone).sortedWith(compareBy({ it.season }, { it.number }))
    }

    /** Frühere Folgen, die letzte zuerst. Extras und richtige Staffeln mischen sich nicht. */
    fun earlier(sources: List<SoundSource>, own: Episode): List<SoundSource> =
        sources.filter { (it.season == 0) == (own.season == 0) }
            .filter { it.season < own.season || (it.season == own.season && it.number < own.number) }
            .asReversed()

    /** Nachbarn derselben Staffel, die nächsten zuerst. Ein Intro kann sich von Staffel zu Staffel ändern. */
    fun neighbors(sources: List<SoundSource>, own: Episode): List<SoundSource> =
        sources.filter { it.season == own.season && it.number != own.number }
            .sortedBy { kotlin.math.abs(it.number - own.number) }

    /**
     * Beschreibt, womit sich eine Folge vergleichen lässt. Ändert sich das, etwa durch neue Folgen, lohnt sich eine
     * neue Suche. Gelöschte Folgen ändern nichts: Was gefunden wurde, stimmt weiter.
     */
    fun basis(earlier: Int, neighbors: Int, handMarks: Int): String = "${minOf(earlier, 2)}/${minOf(neighbors, 2)}/$handMarks"

    /** Ob das gespeicherte Ergebnis noch gilt. */
    fun isCurrent(stored: StoredSkips?, basis: String): Boolean {
        if (stored == null || stored.version != VERSION) return false
        val old = stored.basis.split('/').mapNotNull { it.toIntOrNull() }
        val new = basis.split('/').mapNotNull { it.toIntOrNull() }
        if (old.size != 3 || new.size != 3 || old[2] != new[2]) return false
        return old[0] >= new[0] && old[1] >= new[1]
    }

    /** Die nächsten Folgen nach [file] in der Reihenfolge, in der sie gleich gebraucht werden. */
    fun upcoming(title: MediaTitle, file: VideoFile, count: Int = AHEAD): List<Episode> {
        val result = ArrayList<Episode>()
        var current = file
        while (result.size < count) {
            val next = WatchLogic.nextEpisode(title, current) ?: break
            result += next
            current = next.file
        }
        return result
    }

    /** Was vor dem Schauen vorbereitet wird: bei jeder angefangenen Serie die Folge, die dran ist, und die danach. */
    fun beforeWatching(titles: List<MediaTitle>, progress: Map<String, Progress>, maxTitles: Int): List<Pair<MediaTitle, Episode>> =
        titles.filter { it.kind == TitleKind.SERIES }
            .mapNotNull { title -> WatchLogic.continueTarget(title, progress)?.episode?.let { title to it } }
            .sortedByDescending { (title, _) -> WatchLogic.lastActivity(title, progress) }
            .take(maxTitles)
            .flatMap { (title, episode) -> (listOf(episode) + upcoming(title, episode.file, 1)).map { title to it } }

    /** Alles, für die Zeit am Ladegerät. Angefangene Serien kommen zuerst, dann die zuletzt hinzugefügten. */
    fun everything(titles: List<MediaTitle>, progress: Map<String, Progress>): List<Pair<MediaTitle, Episode>> =
        titles.filter { it.kind == TitleKind.SERIES && it.episodes.size > 1 }
            .sortedWith(
                compareByDescending<MediaTitle> { WatchLogic.lastActivity(it, progress) }.thenByDescending { it.addedAt },
            )
            .flatMap { title ->
                // Ungesehene Folgen werden eher gebraucht.
                title.episodes.sortedBy { progress[it.file.progressKey]?.watched == true }.map { title to it }
            }

    fun remember(old: List<SoundTrace>, new: List<SoundSource>): List<SoundTrace> {
        val added = new.map { SoundTrace(it.season, it.number, it.numberEnd, it.key) }
        val places = added.mapTo(HashSet()) { it.season to it.number }
        return (old.filter { (it.season to it.number) !in places } + added).takeLast(MAX_TRACES)
    }
}
