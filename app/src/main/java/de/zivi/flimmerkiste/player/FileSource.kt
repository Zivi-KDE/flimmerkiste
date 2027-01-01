package de.zivi.flimmerkiste.player

import android.content.ContentResolver
import android.net.Uri
import android.os.ParcelFileDescriptor
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

/** Läuft neben der Wiedergabe. Auf langsamen SD-Karten dauern viele kleine Stücke ein paar Sekunden. */
private const val MAX_DURATION_NANOS = 20_000_000_000L

/** Öffnet eine Videodatei zum Lesen an beliebigen Stellen. Liefert null, wenn das nicht geht. */
internal fun <T : Any> ContentResolver.readSource(uri: Uri, action: (ByteSource) -> T?): T? =
    try {
        openFileDescriptor(uri, "r")?.let { descriptor ->
            ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { stream -> action(ChannelSource(stream.channel)) }
        }
    } catch (_: Exception) {
        // Fehler beim Öffnen meldet der Player selbst.
        null
    }

/** Dauer einer MP4-Datei in Stücken. Für alle anderen Dateien null. */
internal suspend fun ContentResolver.fragmentedMp4DurationMs(uri: Uri): Long? = withContext(Dispatchers.IO) {
    val deadline = System.nanoTime() + MAX_DURATION_NANOS
    readSource(uri) { source ->
        Mp4DurationReader(source) { !isActive || System.nanoTime() > deadline }.durationMs()
    }
}

/** Format und Aufbau einer Datei für die technischen Angaben. Liefert null, wenn sie sich nicht öffnen lässt. */
internal suspend fun ContentResolver.fileFacts(uri: Uri): FileFacts? = withContext(Dispatchers.IO) {
    val deadline = System.nanoTime() + MAX_DURATION_NANOS
    readSource(uri) { source -> FileInspector(source) { !isActive || System.nanoTime() > deadline }.inspect() }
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
