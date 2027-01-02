package de.zivi.flimmerkiste.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import de.zivi.flimmerkiste.skip.FrameLook
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/** Holt Standbilder aus Videodateien und legt sie verkleinert im Cache ab. */
class FrameStore(private val context: Context) {
    private val directory = File(context.cacheDir, "standbilder")
    private val gate = Semaphore(MAX_PARALLEL)
    private val ready = ConcurrentHashMap<String, File>()
    private val failed: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** Ein schon geladenes Standbild, ohne auf den Speicher zuzugreifen. */
    fun known(file: VideoFile): File? = ready[file.progressKey]

    /** Liefert null, wenn sich aus der Datei kein Bild gewinnen lässt. */
    suspend fun load(file: VideoFile): File? = withContext(Dispatchers.IO) {
        val key = file.progressKey
        val target = File(directory, fileName(key))
        if (target.length() == 0L && key !in failed) {
            gate.withPermit {
                // Eine andere Zeile kann dasselbe Bild inzwischen geholt haben.
                if (target.length() == 0L && !create(file, target)) {
                    ensureActive()
                    failed.add(key)
                }
            }
        }
        if (target.length() > 0L) target.also { ready[key] = it } else null
    }

    /** Räumt das Standbild einer gelöschten Datei weg. */
    suspend fun forget(file: VideoFile) = withContext(Dispatchers.IO) {
        ready.remove(file.progressKey)
        File(directory, fileName(file.progressKey)).delete()
        Unit
    }

    private fun create(file: VideoFile, target: File): Boolean {
        val frame = VideoProbe.frame(context, Uri.parse(file.uri), MAX_SIZE) ?: return false
        val temporary = File(directory, target.name + ".neu")
        return try {
            directory.mkdirs()
            FileOutputStream(temporary).use { frame.compress(Bitmap.CompressFormat.JPEG, QUALITY, it) }
            temporary.renameTo(target)
        } catch (_: Exception) {
            temporary.delete()
            false
        }
    }

    private fun fileName(key: String): String =
        MessageDigest.getInstance("SHA-256").digest(key.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) } + ".jpg"

    private companion object {
        const val MAX_PARALLEL = 2
        const val MAX_SIZE = 640
        const val QUALITY = 82
    }
}

/** Liest Dauer und Bilder einer Videodatei über Android selbst. */
object VideoProbe {
    private const val DARK = 24
    private const val SAMPLES = 16
    private const val LOOK_SIZE = 320
    private const val LOOK_DARK = 40
    private const val LOOK_BRIGHT = 120

    /** Anteile der Laufzeit in Prozent. Der Anfang ist oft schwarz, deshalb beginnt die Suche bei 20. */
    private val PLACES = listOf(20L, 35L, 50L)

    suspend fun durationMs(context: Context, uri: Uri): Long? = withContext(Dispatchers.IO) {
        read(context, uri) { durationOf(it) }
    }

    /** Ein Bild aus der Datei, höchstens [maxSize] breit und hoch. Blockiert den Thread. */
    fun frame(context: Context, uri: Uri, maxSize: Int): Bitmap? = read(context, uri) { retriever ->
        val duration = durationOf(retriever)
        // Ohne Dauer hilft nur ein fester Zeitpunkt.
        val times = if (duration != null) PLACES.map { duration * 1000 * it / 100 } else listOf(60_000_000L, 5_000_000L)
        var result: Bitmap? = null
        for (time in times) {
            val frame = frameAt(retriever, time, maxSize) ?: continue
            result = frame
            if (!isDark(frame)) break
        }
        result
    }

    /** Wie dunkel die Bilder zu [timesMs] sind. Fehlende Bilder fallen weg. Blockiert den Thread. */
    fun looks(context: Context, uri: Uri, timesMs: List<Long>, shouldStop: () -> Boolean): List<FrameLook>? =
        read(context, uri) { retriever ->
            timesMs.mapNotNull { time ->
                if (shouldStop()) return@read null
                frameAt(retriever, time * 1000, LOOK_SIZE)?.let { lookOf(it, time) }
            }
        }

    private fun lookOf(frame: Bitmap, timeMs: Long): FrameLook {
        val pixels = IntArray(frame.width * frame.height)
        frame.getPixels(pixels, 0, frame.width, 0, 0, frame.width, frame.height)
        var dark = 0
        var bright = 0
        for (pixel in pixels) {
            val level = maxOf(Color.red(pixel), Color.green(pixel), Color.blue(pixel))
            if (level < LOOK_DARK) dark++ else if (level > LOOK_BRIGHT) bright++
        }
        return FrameLook(timeMs, dark.toFloat() / pixels.size, bright.toFloat() / pixels.size)
    }

    private fun durationOf(retriever: MediaMetadataRetriever): Long? =
        retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?.takeIf { it > 0 }

    private fun frameAt(retriever: MediaMetadataRetriever, timeUs: Long, maxSize: Int): Bitmap? {
        val option = MediaMetadataRetriever.OPTION_CLOSEST_SYNC
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            return retriever.getScaledFrameAtTime(timeUs, option, maxSize, maxSize)
        }
        val full = retriever.getFrameAtTime(timeUs, option) ?: return null
        val scale = maxSize.toFloat() / maxOf(full.width, full.height)
        if (scale >= 1f) return full
        return Bitmap.createScaledBitmap(
            full,
            (full.width * scale).toInt().coerceAtLeast(1),
            (full.height * scale).toInt().coerceAtLeast(1),
            true,
        )
    }

    private fun isDark(frame: Bitmap): Boolean {
        var sum = 0L
        for (row in 0 until SAMPLES) {
            for (column in 0 until SAMPLES) {
                val pixel = frame.getPixel(frame.width * column / SAMPLES, frame.height * row / SAMPLES)
                sum += maxOf(Color.red(pixel), Color.green(pixel), Color.blue(pixel))
            }
        }
        return sum / (SAMPLES * SAMPLES) < DARK
    }

    private fun <T> read(context: Context, uri: Uri, action: (MediaMetadataRetriever) -> T?): T? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, uri)
            action(retriever)
        } catch (_: Exception) {
            // Unbekanntes Format, beschädigte Datei oder entzogener Zugriff.
            null
        } finally {
            try {
                retriever.release()
            } catch (_: Exception) {
                // Beim Aufräumen ist nichts mehr zu retten.
            }
        }
    }
}
