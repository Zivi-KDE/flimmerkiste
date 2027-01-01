package de.zivi.flimmerkiste.player

import android.content.ContentResolver
import android.net.Uri
import de.zivi.flimmerkiste.data.VideoFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

/** Eigene Sprungstellen. [isForced] heißt: gebaut, weil der Player die Datei für nicht springbar hielt. */
class FoundIndex(val index: SeekIndex, val isForced: Boolean)

/**
 * Erstellt Sprungstellen und merkt sie sich, solange die App läuft.
 *
 * [get] läuft vor jedem Öffnen und hilft nur Dateien, bei denen Media3 sicher scheitert. [force] kommt danach,
 * wenn der Player eine Datei trotzdem für nicht springbar hält.
 */
class SeekIndexCache(private val resolver: ContentResolver) {
    /** [wasForced] verhindert, dass eine vergebliche Suche wiederholt wird. */
    private class Entry(val found: FoundIndex?, val wasForced: Boolean)

    private val entries = LinkedHashMap<String, Entry>()

    /** Liefert null, wenn die Datei keinen eigenen Index braucht oder keiner möglich ist. */
    suspend fun get(file: VideoFile): FoundIndex? {
        known(file)?.let { return it.found }
        return withContext(Dispatchers.IO) {
            val start = System.nanoTime()
            val index = readFrom(file) { source ->
                Mp4Indexer(source) { !isActive || isOver(start, MAX_MP4_NANOS) }.build()
                    ?: MatroskaIndexer(source) { !isActive || isOver(start, MAX_MKV_NANOS) }.build()
            }
            // Nach einem Abbruch ist das Ergebnis unvollständig und darf nicht gemerkt werden.
            ensureActive()
            val found = index?.let { FoundIndex(it, isForced = false) }
            // Ohne Dauer wurde der Durchlauf nicht fertig. Beim nächsten Öffnen klappt es vielleicht.
            if (index == null || index.durationUs != null) remember(file, Entry(found, wasForced = false))
            found
        }
    }

    /** Baut einen Index, ohne vorhandene Tabellen zu beachten. Liefert null, wenn auch das nicht gelingt. */
    suspend fun force(file: VideoFile): FoundIndex? {
        known(file)?.let { if (it.wasForced) return it.found }
        return withContext(Dispatchers.IO) {
            val start = System.nanoTime()
            val shouldStop = { !isActive || isOver(start, MAX_FORCED_NANOS) }
            val index = readFrom(file) { source ->
                Mp4Indexer(source, isForced = true, shouldStop = shouldStop).build()
                    ?: MatroskaIndexer(source, isForced = true, shouldStop = shouldStop).build()
                    ?: TsIndexer(source, shouldStop = shouldStop).build()
            }
            ensureActive()
            val found = index?.let { FoundIndex(it, isForced = true) }
            // Auch ein lückenhafter Index ist beim nächsten Öffnen besser als keiner.
            if (found != null || !isOver(start, MAX_FORCED_NANOS)) remember(file, Entry(found, wasForced = true))
            found
        }
    }

    /** Mit diesem Index ließ sich die Datei nicht abspielen. Künftig läuft sie wieder ohne. */
    fun reject(file: VideoFile) = remember(file, Entry(null, wasForced = true))

    private fun known(file: VideoFile): Entry? = synchronized(entries) { entries[keyOf(file)] }

    private fun remember(file: VideoFile, entry: Entry) {
        synchronized(entries) {
            entries.remove(keyOf(file))
            if (entries.size >= MAX_ENTRIES) entries.remove(entries.keys.first())
            entries[keyOf(file)] = entry
        }
    }

    private fun keyOf(file: VideoFile): String = "${file.id}|${file.size}|${file.modified}"

    /** Jede der Klassen erkennt schnell, ob die Datei sie etwas angeht. */
    private fun readFrom(file: VideoFile, build: (ByteSource) -> SeekIndex?): SeekIndex? =
        resolver.readSource(Uri.parse(file.uri), build)

    private fun isOver(start: Long, limit: Long): Boolean = System.nanoTime() - start > limit

    private companion object {
        const val MAX_ENTRIES = 50

        // Länger soll niemand auf den Start warten. Bis dahin Gefundenes wird benutzt.
        const val MAX_MKV_NANOS = 6_000_000_000L
        const val MAX_MP4_NANOS = 10_000_000_000L

        /** Läuft neben der Wiedergabe und darf deshalb länger dauern. */
        const val MAX_FORCED_NANOS = 25_000_000_000L
    }
}
