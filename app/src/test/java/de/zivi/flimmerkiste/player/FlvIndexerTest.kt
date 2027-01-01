package de.zivi.flimmerkiste.player

import java.io.ByteArrayOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FlvIndexerTest {
    private class Bytes(private val data: ByteArray) : ByteSource {
        override val size: Long = data.size.toLong()

        override fun read(position: Long, count: Int): ByteArray {
            if (position < 0 || position >= data.size) return ByteArray(0)
            val start = position.toInt()
            return data.copyOfRange(start, minOf(data.size, start + count))
        }
    }

    /** Eine FLV-Datei samt der Stellen, an denen ihre Schlüsselbilder stehen. */
    private class Movie(val data: ByteArray, val keyFrames: Map<Long, Long>)

    private fun number(value: Long, count: Int) = ByteArray(count) { (value shr ((count - 1 - it) * 8)).toByte() }

    private fun tag(type: Int, timeMs: Long, content: ByteArray): ByteArray =
        byteArrayOf(type.toByte()) + number(content.size.toLong(), 3) + number(timeMs and 0xFFFFFF, 3) +
            number(timeMs shr 24, 1) + ByteArray(3) + content + number(content.size + 11L, 4)

    /** Inhalt eines Tags: erst die Merkmale, dann Füllung, die nicht wie ein Tag aussieht. */
    private fun content(size: Int, vararg head: Int) =
        ByteArray(size) { if (it < head.size) head[it].toByte() else 0x55 }

    private fun script(durationSeconds: Double?): ByteArray {
        val name = byteArrayOf(2, 0, 10) + "onMetaData".toByteArray() + byteArrayOf(8, 0, 0, 0, 1)
        val entry = if (durationSeconds == null) {
            ByteArray(0)
        } else {
            byteArrayOf(0, 8) + "duration".toByteArray() + byteArrayOf(0) + number(durationSeconds.toRawBits(), 8)
        }
        return tag(18, 0, name + entry + byteArrayOf(0, 0, 9))
    }

    /** Alle 40 ms ein Bild, jedes 25. ein Schlüsselbild, dazwischen Ton. */
    private fun movie(
        frames: Int,
        startMs: Long = 0,
        durationSeconds: Double? = frames * 0.04,
        timeOf: (Int) -> Long = { startMs + it * 40L },
    ): Movie {
        val output = ByteArrayOutputStream()
        output.write("FLV".toByteArray() + byteArrayOf(1, 5) + number(9, 4) + number(0, 4))
        output.write(script(durationSeconds))
        // Einstellungen für den Decoder. Auch sie sehen nach einem Schlüsselbild aus.
        output.write(tag(9, 0, content(40, 0x17, 0)))
        output.write(tag(8, 0, content(4, 0xAF, 0)))
        val keyFrames = LinkedHashMap<Long, Long>()
        for (frame in 0 until frames) {
            val isKey = frame % 25 == 0
            if (isKey) keyFrames[output.size().toLong()] = timeOf(frame)
            output.write(tag(9, timeOf(frame), content(if (isKey) 900 else 200, if (isKey) 0x17 else 0x27, 1)))
            output.write(tag(8, timeOf(frame), content(60, 0xAF, 1)))
        }
        return Movie(output.toByteArray(), keyFrames)
    }

    private fun index(data: ByteArray): SeekIndex? = FlvIndexer(Bytes(data)).build()

    private fun checkPoints(index: SeekIndex, movie: Movie, startMs: Long = 0) {
        assertEquals(0L, index.positions[0])
        assertEquals(0L, index.timesUs[0])
        for (point in 1 until index.size) {
            val timeMs = movie.keyFrames.getValue(index.positions[point])
            assertEquals((timeMs - startMs) * 1000, index.timesUs[point])
            assertTrue(index.timesUs[point] > index.timesUs[point - 1])
        }
    }

    @Test
    fun `gewöhnliche Datei`() {
        val movie = movie(2_500)
        val index = index(movie.data)!!
        checkPoints(index, movie)
        // Hundert Schlüsselbilder. Das erste steht ganz vorn und zählt schon als Anfang der Datei.
        assertEquals(100, index.size)
        assertEquals(2_499 * 40_000L, index.durationUs)
    }

    @Test
    fun `das erweiterte Byte der Zeit zählt mit`() {
        // Unterwegs wird die Zeit größer als drei Bytes.
        val start = 0xFFFFFFL - 10_000
        val movie = movie(1_000, startMs = start, durationSeconds = null)
        val index = index(movie.data)!!
        checkPoints(index, movie, start)
        assertEquals(999 * 40_000L, index.durationUs)
    }

    @Test
    fun `mit Dauer im Kopf zählt die Zeit ab null`() {
        val movie = movie(500, startMs = 3_000)
        checkPoints(index(movie.data)!!, movie)
    }

    @Test
    fun `Reste am Ende stören nicht`() {
        val movie = movie(1_000)
        for (tail in listOf(ByteArray(2_000_000), ByteArray(300_000) { (it * 31 % 251).toByte() })) {
            val index = index(movie.data + tail)!!
            checkPoints(index, movie)
            assertEquals(999 * 40_000L, index.durationUs)
        }
    }

    @Test
    fun `nach einem Rücksprung bleibt die Dauer unbekannt`() {
        val movie = movie(2_000, timeOf = { if (it < 1_000) 100_000L + it * 40 else (it - 1_000) * 40L })
        val index = index(movie.data)!!
        checkPoints(index, movie)
        assertTrue(index.timesUs.last() >= 100_000_000)
        assertNull(index.durationUs)
    }

    @Test
    fun `andere und kaputte Dateien sind harmlos`() {
        assertNull(index(ByteArray(0)))
        assertNull(index(ByteArray(50_000)))
        assertNull(index("FLV".toByteArray()))
        val data = movie(30).data
        for (length in 0..data.size step 7) index(data.copyOf(length))
    }

    @Test
    fun `nach einem Abbruch bleibt die Dauer unbekannt`() {
        val data = movie(2_500).data
        for (limit in 0..40) {
            var calls = 0
            assertNull(FlvIndexer(Bytes(data)) { ++calls > limit }.build()?.durationUs)
        }
    }

    @Test
    fun `jede Stelle kommt genau einmal vor`() {
        for (places in listOf(1, 2, 31, 33, 600)) {
            assertEquals((1 until places).toList(), coarseToFine(places).sorted().toList())
        }
        assertNotNull(coarseToFine(600).first())
    }
}
