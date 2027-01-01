package de.zivi.flimmerkiste.player

import android.content.ContentResolver
import android.net.Uri
import de.zivi.flimmerkiste.data.VideoFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

/** Erstellt Sprungstellen für MKV-Dateien ohne Cues und merkt sie sich, solange die App läuft. */
class SeekIndexCache(private val resolver: ContentResolver) {
    private class Entry(val index: SeekIndex?)

    private val entries = LinkedHashMap<String, Entry>()

    /** Liefert null, wenn die Datei keinen eigenen Index braucht oder keiner möglich ist. */
    suspend fun get(file: VideoFile): SeekIndex? {
        val key = "${file.id}|${file.size}|${file.modified}"
        val known = synchronized(entries) { entries[key] }
        if (known != null) return known.index
        return withContext(Dispatchers.IO) {
            val deadline = System.nanoTime() + MAX_NANOS
            val index = build(Uri.parse(file.uri)) { !isActive || System.nanoTime() > deadline }
            // Nach einem Abbruch ist das Ergebnis unvollständig und darf nicht gemerkt werden.
            ensureActive()
            synchronized(entries) {
                if (entries.size >= MAX_ENTRIES) entries.remove(entries.keys.first())
                entries[key] = Entry(index)
            }
            index
        }
    }

    /** Ohne Index spielt die Datei wie bisher. */
    private fun build(uri: Uri, shouldStop: () -> Boolean): SeekIndex? =
        resolver.readSource(uri) { source -> MatroskaIndexer(source, shouldStop = shouldStop).build() }

    private companion object {
        const val MAX_ENTRIES = 50

        /** Länger soll niemand auf den Start warten. Bis dahin Gefundenes wird benutzt. */
        const val MAX_NANOS = 6_000_000_000L
    }
}
