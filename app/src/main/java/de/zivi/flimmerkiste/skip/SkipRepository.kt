package de.zivi.flimmerkiste.skip

import android.content.Context
import android.net.Uri
import de.zivi.flimmerkiste.data.Episode
import de.zivi.flimmerkiste.data.JsonStore
import de.zivi.flimmerkiste.data.MediaTitle
import de.zivi.flimmerkiste.data.VideoFile
import de.zivi.flimmerkiste.data.VideoProbe
import de.zivi.flimmerkiste.player.readSource
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Was von selbst gefunden wurde. Marken von Hand kommen erst in [SkipRules.merge] dazu. */
data class FoundSkips(val chapters: List<SkipSegment> = emptyList(), val sound: List<SkipSegment> = emptyList())

/**
 * Sucht Intro, Rückblick und Abspann. Alles bleibt auf dem Gerät.
 *
 * Fertige Ergebnisse werden dauerhaft gespeichert und gelten beim nächsten Öffnen sofort. Ein Rückblick beginnt mit der
 * ersten Sekunde, deshalb arbeitet die App voraus: beim Schauen die nächsten Folgen, beim Öffnen der App die angefangenen
 * Serien und am Ladegerät alle.
 */
class SkipRepository(
    private val context: Context,
    private val store: JsonStore<Map<String, Map<SkipKind, SkipMark>>>,
    private val results: JsonStore<Map<String, StoredSkips>>,
    private val traces: JsonStore<Map<String, List<SoundTrace>>>,
) {
    private val resolver = context.contentResolver
    private val reader = AudioPrintReader(context)
    private val files = AudioPrintFiles(File(context.cacheDir, "tonabdruecke"))

    /** Zwei Durchläufe zugleich würden nur die Wiedergabe stören. */
    private val gate = Mutex()

    /** Wie viele Player gerade suchen. Die Vorarbeit im Hintergrund macht solange Platz. */
    private val mutableSearching = MutableStateFlow(0)
    val searching: StateFlow<Int> = mutableSearching.asStateFlow()

    /** Folgen, deren Ton sich nicht lesen ließ. Bis zum nächsten Start der App versucht es die Vorarbeit nicht noch einmal. */
    private val failed: MutableSet<String> = ConcurrentHashMap.newKeySet()

    val marks = store.state

    suspend fun load() {
        store.load()
        results.load()
        traces.load()
    }

    suspend fun setMark(file: VideoFile, kind: SkipKind, mark: SkipMark?) {
        store.update { all ->
            val own = all[file.progressKey].orEmpty()
            val new = if (mark == null) own - kind else own + (kind to mark)
            if (new.isEmpty()) all - file.progressKey else all + (file.progressKey to new)
        }
    }

    /**
     * Meldet jeden Fund, sobald es ihn gibt. Endet, wenn auch die nächsten Folgen vorbereitet sind.
     *
     * @param searchesSound ob der Ton verglichen werden darf. Kapitel werden immer gelesen.
     */
    fun find(title: MediaTitle, file: VideoFile, searchesSound: Boolean): Flow<FoundSkips> = flow {
        mutableSearching.update { it + 1 }
        try {
            val episode = title.episodes.firstOrNull { it.file.id == file.id }
            val stored = if (searchesSound) results.load()[SkipPlan.keyOf(file)] else null
            var found = FoundSkips(sound = stored?.toSegments().orEmpty())
            // Was schon bekannt ist, kommt sofort. Die Kapitel zu lesen dauert einen Moment.
            if (found.sound.isNotEmpty()) emit(found)
            val chapters = chaptersOf(file)
            found = found.copy(chapters = chapters)
            emit(found)
            if (!searchesSound || episode == null) return@flow
            gate.withLock {
                val isActive = currentCoroutineContext().let { context -> { context.isActive } }
                if (!isCurrent(title, episode)) {
                    analyze(title, episode, chapters, isUrgent = true, isActive) { sound ->
                        found = found.copy(sound = sound)
                        emit(found)
                    }
                }
                for (next in SkipPlan.upcoming(title, file)) {
                    if (!isActive()) break
                    if (!isCurrent(title, next)) analyze(title, next, chaptersOf(next.file), isUrgent = false, isActive) {}
                }
            }
        } finally {
            mutableSearching.update { it - 1 }
        }
    }.flowOn(Dispatchers.IO)

    /** Untersucht Folgen im Voraus. Endet, sobald ein Player sucht. Liefert true, wenn alles erledigt ist. */
    suspend fun prepare(plan: List<Pair<MediaTitle, Episode>>): Boolean = withContext(Dispatchers.IO) {
        for ((title, episode) in plan) {
            val key = SkipPlan.keyOf(episode.file)
            if (key in failed || isCurrent(title, episode)) continue
            val isDone = gate.withLock {
                val context = currentCoroutineContext()
                val isActive = { context.isActive && mutableSearching.value == 0 }
                isActive() && analyze(title, episode, chaptersOf(episode.file), isUrgent = false, isActive) {}
            }
            currentCoroutineContext().ensureActive()
            if (isDone) continue
            if (mutableSearching.value > 0) return@withContext false
            failed += key
        }
        true
    }

    private fun chaptersOf(file: VideoFile): List<SkipSegment> =
        // Ohne Dauer gilt beim letzten Kapitel das Ende erst im Player. Die Grenze reicht für jeden Abspann.
        resolver.readSource(Uri.parse(file.uri)) { ChapterReader(it).read() }.orEmpty()
            .let { list -> ChapterRules.segments(list, list.maxOfOrNull { it.startMs }?.plus(LAST_CHAPTER_MS) ?: 0L) }

    private suspend fun sources(title: MediaTitle): List<SoundSource> =
        SkipPlan.sources(title, traces.load()[title.id].orEmpty())

    private suspend fun basis(title: MediaTitle, episode: Episode, all: List<SoundSource>): String =
        SkipPlan.basis(
            earlier = SkipPlan.earlier(all, episode).size,
            neighbors = SkipPlan.neighbors(all, episode).size,
            handMarks = fromHand(title, episode, SkipKind.INTRO).fold(0) { sum, (_, mark) -> 31 * sum + (mark.startMs + 7 * mark.endMs).toInt() },
        )

    private suspend fun isCurrent(title: MediaTitle, episode: Episode): Boolean =
        SkipPlan.isCurrent(results.load()[SkipPlan.keyOf(episode.file)], basis(title, episode, sources(title)))

    /**
     * Untersucht eine Folge und speichert das Ergebnis. Liefert false nach einem Abbruch oder wenn der Ton fehlt.
     *
     * @param isUrgent die Folge läuft gerade. Dann zählt jede Sekunde, und erste Funde werden sofort gemeldet.
     */
    private suspend fun analyze(
        title: MediaTitle,
        episode: Episode,
        chapters: List<SkipSegment>,
        isUrgent: Boolean,
        isActive: () -> Boolean,
        report: suspend (List<SkipSegment>) -> Unit,
    ): Boolean {
        val file = episode.file
        val finder = SkipFinder { !isActive() }
        val known = chapters.map { it.kind }.toSet()
        val all = sources(title)
        val basis = basis(title, episode, all)
        val earlier = SkipPlan.earlier(all, episode).take(MAX_EARLIER)
        val neighbors = SkipPlan.neighbors(all, episode).take(MAX_NEIGHBORS)
        val used = ArrayList<SoundSource>()
        var sound = emptyList<SkipSegment>()

        suspend fun set(kind: SkipKind, new: SkipSegment?) {
            if (kind in known || !isActive()) return
            val changed = sound.filter { it.kind != kind } + listOfNotNull(new)
            if (changed == sound) return
            sound = changed
            report(sound)
        }

        fun headOf(source: SoundSource): AudioPrint? = head(source, isActive)?.also { used += source }
        fun wholeOf(source: SoundSource): AudioPrint? = whole(source, isActive)?.also { used += source }

        // 0. Läuft die Folge schon und ist nichts vorbereitet, genügt erst einmal ein kurzes Stück beider Folgen.
        if (isUrgent && SkipKind.INTRO !in known && files.read(SkipPlan.keyOf(file)) == null) {
            neighbors.firstOrNull { it.file != null }?.let { other -> set(SkipKind.INTRO, quickIntro(finder, file, other, isActive)) }
        }
        val head = files.read(SkipPlan.keyOf(file)) ?: read(file, SkipFinder.HEAD_MS, isUrgent, isActive) ?: return false
        used += all.filter { it.key == SkipPlan.keyOf(file) }

        // 1. Sind frühere Folgen schon bekannt, steht der Rückblick sofort fest. Er läuft ja schon.
        val ready = earlier.mapNotNull { files.read(it.key) }
        if (isUrgent && ready.any { it.isWhole }) {
            val quick = ready.firstNotNullOfOrNull { finder.intro(head, it) }
            if (quick != null) set(SkipKind.INTRO, quick)
            set(SkipKind.RECAP, finder.recap(head, ready, quick))
        }

        // 2. Das Intro. Eine Folge ohne Intro daneben soll die Suche nicht verderben.
        // Was jemand in einer anderen Folge von Hand festgelegt hat, geht dabei vor.
        var intro: SkipSegment? = fromHand(title, episode, SkipKind.INTRO).firstNotNullOfOrNull { (other, mark) ->
            all.firstOrNull { it.key == SkipPlan.keyOf(other) }?.let(::headOf)?.let { finder.locate(head, it, mark) }
        }
        for (other in neighbors) {
            if (intro != null || !isActive()) break
            intro = headOf(other)?.let { finder.intro(head, it) }
        }
        // In der ersten Folge einer Staffel hilft manchmal noch die vorige Staffel.
        if (intro == null && isActive()) {
            intro = earlier.firstOrNull { it.season != episode.season }?.let(::headOf)?.let { finder.intro(head, it) }
        }
        set(SkipKind.INTRO, intro)

        // 3. Der Rückblick, jetzt mit Intro und den ganzen vorigen Folgen. Er zeigt oft auch Szenen von weiter vorn.
        var previous: AudioPrint? = null
        if (earlier.isNotEmpty()) {
            val wholes = ArrayList<AudioPrint>()
            for ((place, source) in earlier.withIndex()) {
                if (!isActive()) return false
                val print = if (place < READ_EARLIER) wholeOf(source) else files.read(source.key)
                if (place == 0) previous = print?.takeIf { it.isWhole }
                if (print != null) wholes += print
                // Schon nach der ersten ganzen Folge lohnt sich ein Blick, der Rest macht es nur genauer.
                if (isUrgent && place == 0) set(SkipKind.RECAP, finder.recap(head, wholes, intro))
            }
            set(SkipKind.RECAP, finder.recap(head, wholes, intro))
        }

        // 4. Der Abspann braucht zwei ganze Folgen.
        val own = whole(all.first { it.key == SkipPlan.keyOf(file) }, isActive) ?: return false
        if (SkipKind.CREDITS !in known) {
            val other = previous ?: neighbors.firstOrNull { it.number > episode.number }?.let(::wholeOf)
            // Wechselt die Musik im Abspann jedes Mal, hilft nur das Bild: helle Schrift auf dunklem Grund.
            set(SkipKind.CREDITS, other?.let { finder.credits(own, it) } ?: pictureCredits(file, isActive))
        }
        if (episode.numberEnd != null && intro != null && SkipKind.INTRO !in known) {
            finder.secondIntro(own, intro)?.let { second ->
                sound = sound + second
                report(sound)
            }
        }
        if (!isActive()) return false
        val result = StoredSkips(SkipPlan.VERSION, basis, sound.map { StoredSegment(it.kind, it.startMs, it.endMs) })
        results.update { it + (SkipPlan.keyOf(file) to result) }
        traces.update { it + (title.id to SkipPlan.remember(it[title.id].orEmpty(), used)) }
        return true
    }

    /** Vergleicht nur die ersten Minuten zweier Folgen, beide gleichzeitig gelesen. */
    private suspend fun quickIntro(finder: SkipFinder, file: VideoFile, other: SoundSource, isActive: () -> Boolean): SkipSegment? =
        coroutineScope {
            val own = async(Dispatchers.IO) { reader.read(Uri.parse(file.uri), QUICK_MS, isUrgent = true) { !isActive() } }
            val known = files.read(other.key)
            val second = async(Dispatchers.IO) {
                known ?: other.file?.let { reader.read(Uri.parse(it.uri), QUICK_MS, isUrgent = true) { !isActive() } }
            }
            val a = own.await()
            val b = second.await()
            if (a == null || b == null) null else finder.intro(a, b)
        }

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

    private fun head(source: SoundSource, isActive: () -> Boolean): AudioPrint? =
        files.read(source.key) ?: source.file?.let { read(it, SkipFinder.HEAD_MS, false, isActive) }

    private fun whole(source: SoundSource, isActive: () -> Boolean): AudioPrint? =
        files.read(source.key)?.takeIf { it.isWhole } ?: source.file?.let { read(it, null, false, isActive) }

    private fun read(file: VideoFile, untilMs: Long?, isUrgent: Boolean, isActive: () -> Boolean): AudioPrint? =
        reader.read(Uri.parse(file.uri), untilMs, isUrgent) { !isActive() }?.also { files.write(SkipPlan.keyOf(file), it) }

    private companion object {
        const val MAX_EARLIER = 5
        const val MAX_NEIGHBORS = 3

        /** So viele frühere Folgen werden für den Rückblick ganz gelesen. Weitere zählen, wenn ihr Abdruck schon da ist. */
        const val READ_EARLIER = 2
        const val QUICK_MS = 4 * 60_000L
        const val LAST_CHAPTER_MS = 10 * 60_000L
    }
}
