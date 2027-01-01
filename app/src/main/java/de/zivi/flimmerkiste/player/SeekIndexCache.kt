package de.zivi.flimmerkiste.player

import android.content.ContentResolver
import android.net.Uri
import de.zivi.flimmerkiste.data.VideoFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

/**
 * Erstellt Sprungstellen für MKV-Dateien ohne Cues und für MP4-Dateien in Stücken ohne brauchbare Tabelle.
 * Merkt sie sich, solange die App läuft.
 */
class SeekIndexCache(private val resolver: ContentResolver) {
    private class Entry(val index: SeekIndex?)

    private val entries = LinkedHashMap<String, Entry>()

    /** Liefert null, wenn die Datei keinen eigenen Index braucht oder keiner möglich ist. */
    suspend fun get(file: VideoFile): SeekIndex? {
        val key = "${file.id}|${file.size}|${file.modified}"
        val known = synchronized(entries) { entries[key] }
        if (known != null) return known.index
        return withContext(Dispatchers.IO) {
            val index = build(Uri.parse(file.uri)) { !isActive }
            // Nach einem Abbruch ist das Ergebnis unvollständig und darf nicht gemerkt werden.
            ensureActive()
            // Ohne Dauer wurde der Durchlauf nicht fertig. Beim nächsten Öffnen klappt es vielleicht.
            if (index == null || index.durationUs != null) {
                synchronized(entries) {
                    if (entries.size >= MAX_ENTRIES) entries.remove(entries.keys.first())
                    entries[key] = Entry(index)
                }
            }
            index
        }
    }

    /** Ohne Index spielt die Datei wie bisher. Jede Klasse erkennt schnell, ob die Datei sie etwas angeht. */
    private fun build(uri: Uri, isCancelled: () -> Boolean): SeekIndex? {
        val start = System.nanoTime()
        fun after(limit: Long): () -> Boolean = { isCancelled() || System.nanoTime() - start > limit }
        return resolver.readSource(uri) { source ->
            Mp4Indexer(source, after(MAX_MP4_NANOS)).build()
                ?: MatroskaIndexer(source, shouldStop = after(MAX_MKV_NANOS)).build()
        }
    }

    private companion object {
        const val MAX_ENTRIES = 50

        // Länger soll niemand auf den Start warten. Bis dahin Gefundenes wird benutzt.
        const val MAX_MKV_NANOS = 6_000_000_000L
        const val MAX_MP4_NANOS = 10_000_000_000L
    }
}
