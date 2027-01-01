package de.zivi.flimmerkiste.player

import android.content.ContentResolver
import android.net.Uri
import android.os.ParcelFileDescriptor
import de.zivi.flimmerkiste.data.VideoFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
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

    private fun build(uri: Uri, shouldStop: () -> Boolean): SeekIndex? =
        try {
            resolver.openFileDescriptor(uri, "r")?.let { descriptor ->
                ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { stream ->
                    MatroskaIndexer(ChannelSource(stream.channel), shouldStop = shouldStop).build()
                }
            }
        } catch (_: Exception) {
            // Ohne Index spielt die Datei wie bisher. Fehler beim Öffnen meldet der Player selbst.
            null
        }

    private class ChannelSource(private val channel: FileChannel) : ByteSource {
        override val size: Long = channel.size()

        override fun read(position: Long, count: Int): ByteArray {
            if (position < 0 || position >= size) return ByteArray(0)
            val buffer = ByteBuffer.allocate(minOf(count.toLong(), size - position).toInt())
            while (buffer.hasRemaining()) {
                if (channel.read(buffer, position + buffer.position()) < 0) break
            }
            return if (buffer.hasRemaining()) buffer.array().copyOf(buffer.position()) else buffer.array()
        }
    }

    private companion object {
        const val MAX_ENTRIES = 50

        /** Länger soll niemand auf den Start warten. Bis dahin Gefundenes wird benutzt. */
        const val MAX_NANOS = 6_000_000_000L
    }
}
