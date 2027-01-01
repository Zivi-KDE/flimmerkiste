package de.zivi.flimmerkiste.skip

import android.content.Context
import android.net.Uri
import de.zivi.flimmerkiste.data.Episode
import de.zivi.flimmerkiste.data.JsonStore
import de.zivi.flimmerkiste.data.MediaTitle
import de.zivi.flimmerkiste.data.VideoFile
import de.zivi.flimmerkiste.data.VideoProbe
import de.zivi.flimmerkiste.data.WatchLogic
import de.zivi.flimmerkiste.player.readSource
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Was von selbst gefunden wurde. Marken von Hand kommen erst in [SkipRules.merge] dazu. */
data class FoundSkips(val chapters: List<SkipSegment> = emptyList(), val sound: List<SkipSegment> = emptyList())

/**
 * Sucht Intro, Rückblick und Abspann. Alles bleibt auf dem Gerät.
 *
 * Während eine Folge läuft, wird auch die nächste vorbereitet. Deren Rückblick beginnt sofort und käme sonst zu spät.
 */
class SkipRepository(private val context: Context, private val store: JsonStore<Map<String, Map<SkipKind, SkipMark>>>) {
    private val resolver = context.contentResolver
    private val reader = AudioPrintReader(context)
    private val files = AudioPrintFiles(File(context.cacheDir, "tonabdruecke"))

    /** Zwei Durchläufe zugleich würden nur die Wiedergabe stören. */
    private val gate = Mutex()

    val marks = store.state

    suspend fun load() {
        store.load()
    }

    suspend fun setMark(file: VideoFile, kind: SkipKind, mark: SkipMark?) {
        store.update { all ->
            val own = all[file.progressKey].orEmpty()
            val new = if (mark == null) own - kind else own + (kind to mark)
            if (new.isEmpty()) all - file.progressKey else all + (file.progressKey to new)
        }
    }

    /**
     * Meldet jeden Fund, sobald es ihn gibt. Endet, wenn auch die nächste Folge vorbereitet ist.
     *
     * @param searchesSound ob der Ton verglichen werden darf. Kapitel werden immer gelesen.
     */
    fun find(title: MediaTitle, file: VideoFile, searchesSound: Boolean): Flow<FoundSkips> = flow {
        // Ohne Dauer gilt beim letzten Kapitel das Ende erst im Player. Die Grenze reicht für jeden Abspann.
        val chapters = resolver.readSource(Uri.parse(file.uri)) { ChapterReader(it).read() }.orEmpty()
            .let { list -> ChapterRules.segments(list, list.maxOfOrNull { it.startMs }?.plus(LAST_CHAPTER_MS) ?: 0L) }
        var found = FoundSkips(chapters)
        emit(found)
        val index = title.episodes.indexOfFirst { it.file.id == file.id }
        if (!searchesSound || index < 0) return@flow
        gate.withLock {
            val isActive = currentCoroutineContext().let { context -> { context.isActive } }
            val finder = SkipFinder { !isActive() }
            val known = chapters.map { it.kind }.toSet()
            suspend fun report(new: SkipSegment?) {
                if (new == null || !isActive()) return
                found = found.copy(sound = found.sound.filter { it.kind != new.kind } + new)
                emit(found)
            }

            val episode = title.episodes[index]
            val earlier = earlier(title, index)
            val next = WatchLogic.nextEpisode(title, file)
            val head = head(file, isActive) ?: return@withLock

            // 1. Sind frühere Folgen schon bekannt, steht der Rückblick sofort fest. Er läuft ja schon.
            val ready = earlier.mapNotNull { files.read(keyOf(it.file)) }
            if (ready.any { it.isWhole }) {
                val quickIntro = ready.firstNotNullOfOrNull { finder.intro(head, it) }
                if (SkipKind.INTRO !in known) report(quickIntro)
                if (SkipKind.RECAP !in known) report(finder.recap(head, ready, quickIntro))
            }

            // 2. Das Intro. Eine Folge ohne Intro daneben soll die Suche nicht verderben.
            // Was jemand in einer anderen Folge von Hand festgelegt hat, geht dabei vor.
            var intro: SkipSegment? = fromHand(title, episode, SkipKind.INTRO)
                .firstNotNullOfOrNull { (other, mark) -> head(other, isActive)?.let { finder.locate(head, it, mark) } }
            for (other in neighbors(title, episode, index)) {
                if (intro != null || !isActive()) break
                intro = head(other.file, isActive)?.let { finder.intro(head, it) }
            }
            if (SkipKind.INTRO !in known) report(intro)

            // 3. Der Rückblick noch einmal genau, jetzt mit Intro und ganzer voriger Folge.
            val previous = earlier.firstOrNull()?.let { whole(it.file, isActive) }
            if (SkipKind.RECAP !in known && earlier.isNotEmpty()) {
                val recap = finder.recap(head, earlier.mapNotNull { files.read(keyOf(it.file)) }, intro)
                if (recap == null && isActive()) {
                    found = found.copy(sound = found.sound.filter { it.kind != SkipKind.RECAP })
                    emit(found)
                }
                report(recap)
            }

            // 4. Der Abspann braucht zwei ganze Folgen.
            val own = whole(file, isActive) ?: return@withLock
            val other = previous ?: next?.let { whole(it.file, isActive) }
            if (SkipKind.CREDITS !in known) {
                // Wechselt die Musik im Abspann jedes Mal, hilft nur das Bild: helle Schrift auf dunklem Grund.
                report(other?.let { finder.credits(own, it) } ?: pictureCredits(file, isActive))
            }
            if (episode.numberEnd != null && intro != null && SkipKind.INTRO !in known) {
                finder.secondIntro(own, intro)?.let { second ->
                    found = found.copy(sound = found.sound + second)
                    emit(found)
                }
            }

            // 5. Vorarbeit für die nächste Folge.
            if (next != null) head(next.file, isActive)
        }
    }.flowOn(Dispatchers.IO)

    private fun earlier(title: MediaTitle, index: Int): List<Episode> {
        val own = title.episodes[index]
        return title.episodes.subList(0, index).asReversed()
            .filter { (it.season == 0) == (own.season == 0) && it.file.id != own.file.id }
            .filter { it.season != own.season || it.number < own.number }
            .take(MAX_EARLIER)
    }

    /** Nachbarn derselben Staffel, die nächsten zuerst. Ein Intro kann sich von Staffel zu Staffel ändern. */
    private fun neighbors(title: MediaTitle, own: Episode, index: Int): List<Episode> =
        title.episodes.withIndex()
            .filter { (_, other) -> other.season == own.season && other.number != own.number }
            .sortedBy { (place, _) -> kotlin.math.abs(place - index) }
            .take(MAX_NEIGHBORS)
            .map { it.value }

    private suspend fun fromHand(title: MediaTitle, own: Episode, kind: SkipKind): List<Pair<VideoFile, SkipSegment>> {
        val all = store.load()
        return title.episodes.filter { it.season == own.season && it.file.id != own.file.id }.mapNotNull { other ->
            val mark = all[other.file.progressKey]?.get(kind) ?: return@mapNotNull null
            val start = mark.startMs ?: return@mapNotNull null
            val end = mark.endMs ?: return@mapNotNull null
            if (mark.off) null else other.file to SkipSegment(kind, start, end, SkipSource.HAND)
        }.take(MAX_NEIGHBORS)
    }

    private suspend fun pictureCredits(file: VideoFile, isActive: () -> Boolean): SkipSegment? {
        val uri = Uri.parse(file.uri)
        val durationMs = VideoProbe.durationMs(context, uri) ?: return null
        val looks = VideoProbe.looks(context, uri, PictureCredits.times(durationMs)) { !isActive() } ?: return null
        return PictureCredits.find(looks, durationMs)
    }

    private fun head(file: VideoFile, isActive: () -> Boolean): AudioPrint? =
        files.read(keyOf(file)) ?: read(file, SkipFinder.HEAD_MS, isActive)

    private fun whole(file: VideoFile, isActive: () -> Boolean): AudioPrint? =
        files.read(keyOf(file))?.takeIf { it.isWhole } ?: read(file, null, isActive)

    private fun read(file: VideoFile, untilMs: Long?, isActive: () -> Boolean): AudioPrint? =
        reader.read(Uri.parse(file.uri), untilMs) { !isActive() }?.also { files.write(keyOf(file), it) }

    private fun keyOf(file: VideoFile): String = "${file.progressKey}|${file.modified}"

    private companion object {
        const val MAX_EARLIER = 4
        const val MAX_NEIGHBORS = 3
        const val LAST_CHAPTER_MS = 10 * 60_000L
    }
}
