package de.zivi.flimmerkiste.skip

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.Process
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.inspector.MediaExtractorCompat
import de.zivi.flimmerkiste.player.defaultExtractors
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Gemeinsame Sicht auf die beiden Leser. */
private interface Samples {
    val trackCount: Int
    fun format(track: Int): MediaFormat
    fun select(track: Int)
    fun read(buffer: ByteBuffer): Int
    fun timeUs(): Long
    fun advance()
    fun release()
}

private class Media3Samples(context: Context, uri: Uri) : Samples {
    private val extractor = MediaExtractorCompat(defaultExtractors(), DefaultDataSource.Factory(context)).apply {
        try {
            setDataSource(uri, 0L)
        } catch (e: Exception) {
            release()
            throw e
        }
    }
    override val trackCount get() = extractor.trackCount
    override fun format(track: Int): MediaFormat = extractor.getTrackFormat(track)
    override fun select(track: Int) = extractor.selectTrack(track)
    override fun read(buffer: ByteBuffer) = extractor.readSampleData(buffer, 0)
    override fun timeUs() = extractor.sampleTime
    override fun advance() {
        extractor.advance()
    }
    override fun release() = extractor.release()
}

private class PlatformSamples(context: Context, uri: Uri) : Samples {
    private val extractor = MediaExtractor().apply {
        try {
            setDataSource(context, uri, null)
        } catch (e: Exception) {
            release()
            throw e
        }
    }
    override val trackCount get() = extractor.trackCount
    override fun format(track: Int): MediaFormat = extractor.getTrackFormat(track)
    override fun select(track: Int) = extractor.selectTrack(track)
    override fun read(buffer: ByteBuffer) = extractor.readSampleData(buffer, 0)
    override fun timeUs() = extractor.sampleTime
    override fun advance() {
        extractor.advance()
    }
    override fun release() = extractor.release()
}

/** Liest die Tonspur einer Videodatei und macht daraus einen [AudioPrint]. Blockiert den Thread. */
class AudioPrintReader(private val context: Context) {

    /**
     * Liefert null, wenn sich der Ton nicht lesen lässt oder [shouldStop] abbricht.
     *
     * @param untilMs so weit wird gelesen, null für die ganze Datei
     * @param isUrgent die Folge läuft gerade. Sonst liest die App so sparsam wie möglich.
     */
    fun read(uri: Uri, untilMs: Long?, isUrgent: Boolean = false, shouldStop: () -> Boolean): AudioPrint? {
        val priority = Process.getThreadPriority(Process.myTid())
        return try {
            // Die Wiedergabe geht vor. Im Hintergrund nutzt Android nur die sparsamen Kerne.
            Process.setThreadPriority(if (isUrgent) URGENT_PRIORITY else Process.THREAD_PRIORITY_BACKGROUND)
            // Media3 liest dieselben Dateien wie der Player und zählt die Zeit genauso. Android hilft beim Rest.
            read(untilMs, shouldStop) { Media3Samples(context, uri) }
                ?: if (shouldStop()) null else read(untilMs, shouldStop) { PlatformSamples(context, uri) }
        } finally {
            Process.setThreadPriority(priority)
        }
    }

    private fun read(untilMs: Long?, shouldStop: () -> Boolean, open: () -> Samples): AudioPrint? {
        var extractor: Samples? = null
        var codec: MediaCodec? = null
        return try {
            extractor = open()
            val track = pickTrack(extractor) ?: return null
            extractor.select(track)
            val format = extractor.format(track)
            val mime = format.getString(MediaFormat.KEY_MIME) ?: return null
            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(format, null, null, 0)
            codec.start()
            decode(extractor, codec, untilMs, shouldStop)
        } catch (_: Exception) {
            // Kein Decoder für dieses Format, beschädigte Datei oder entzogener Zugriff. Dann gibt es eben keinen Knopf.
            null
        } finally {
            try {
                codec?.release()
            } catch (_: Exception) {
                // Beim Aufräumen ist nichts mehr zu retten.
            }
            extractor?.release()
        }
    }

    /** Die deutsche Tonspur, sonst die erste. Bei allen Folgen dieselbe Wahl, sonst passte der Vergleich nicht. */
    private fun pickTrack(extractor: Samples): Int? {
        val tracks = (0 until extractor.trackCount).filter { index ->
            extractor.format(index).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
        }
        return tracks.firstOrNull { index ->
            val format = extractor.format(index)
            format.containsKey(MediaFormat.KEY_LANGUAGE) && format.getString(MediaFormat.KEY_LANGUAGE) in GERMAN
        } ?: tracks.firstOrNull()
    }

    private fun decode(
        extractor: Samples,
        codec: MediaCodec,
        untilMs: Long?,
        shouldStop: () -> Boolean,
    ): AudioPrint? {
        val printer = AudioPrinter()
        val info = MediaCodec.BufferInfo()
        var rate = 0
        var channels = 0
        var isFloat = false
        var isInputDone = false
        var firstUs = -1L
        var writtenUs = 0L
        var idle = 0
        var isWhole = false
        while (true) {
            if (shouldStop()) return null
            if (!isInputDone) {
                val index = codec.dequeueInputBuffer(WAIT_US)
                if (index >= 0) {
                    val buffer = codec.getInputBuffer(index) ?: return null
                    val size = extractor.read(buffer)
                    if (size < 0) {
                        codec.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        isInputDone = true
                    } else {
                        codec.queueInputBuffer(index, 0, size, extractor.timeUs().coerceAtLeast(0), 0)
                        extractor.advance()
                    }
                }
            }
            val index = codec.dequeueOutputBuffer(info, WAIT_US)
            if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                val format = codec.outputFormat
                rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                isFloat = format.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                    format.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
                continue
            }
            if (index < 0) {
                // Manche Decoder melden das Ende nie.
                if (++idle > MAX_IDLE) {
                    if (!isInputDone) return null
                    isWhole = true
                    break
                }
                continue
            }
            idle = 0
            if (info.size > 0 && rate > 0 && channels > 0) {
                val buffer = codec.getOutputBuffer(index) ?: return null
                // MPEG-TS beginnt oft nicht bei null. Der Player zählt dort ab dem ersten Bild.
                if (firstUs < 0) firstUs = if (info.presentationTimeUs > MAX_START_US) info.presentationTimeUs else 0L
                val gap = info.presentationTimeUs - firstUs - writtenUs
                if (gap in MIN_GAP_US..MAX_GAP_US) {
                    printer.addSilence(gap / 1000)
                    writtenUs += gap / 1000 * 1000
                }
                val length = add(printer, buffer, info, rate, channels, isFloat)
                writtenUs += length * 1_000_000L / rate
            }
            codec.releaseOutputBuffer(index, false)
            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                isWhole = true
                break
            }
            if (untilMs != null && writtenUs >= untilMs * 1000) break
        }
        return printer.result(isWhole).takeIf { it.size > 0 }
    }

    /** Mischt alle Kanäle zu einem. Liefert die Anzahl der Werte je Kanal. */
    private fun add(
        printer: AudioPrinter,
        buffer: ByteBuffer,
        info: MediaCodec.BufferInfo,
        rate: Int,
        channels: Int,
        isFloat: Boolean,
    ): Int {
        buffer.position(info.offset)
        buffer.limit(info.offset + info.size)
        buffer.order(ByteOrder.nativeOrder())
        if (isFloat) {
            val data = buffer.asFloatBuffer()
            val length = data.remaining() / channels
            printer.add(length, rate) { frame ->
                var sum = 0f
                for (channel in 0 until channels) sum += data.get(frame * channels + channel)
                sum / channels
            }
            return length
        }
        val data = buffer.asShortBuffer()
        val length = data.remaining() / channels
        printer.add(length, rate) { frame ->
            var sum = 0f
            for (channel in 0 until channels) sum += data.get(frame * channels + channel)
            sum / channels / Short.MAX_VALUE
        }
        return length
    }

    private companion object {
        const val WAIT_US = 5_000L

        /** Knapp unter der normalen Priorität und damit auch auf den schnellen Kernen. */
        const val URGENT_PRIORITY = 4
        const val MAX_IDLE = 1_000
        const val MAX_START_US = 10_000_000L
        const val MIN_GAP_US = 200_000L
        const val MAX_GAP_US = 600_000_000L
        val GERMAN = setOf("de", "deu", "ger")
    }
}
