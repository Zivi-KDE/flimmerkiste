package de.zivi.flimmerkiste.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TsIndexerTest {
    private class Bytes(private val data: ByteArray) : ByteSource {
        override val size: Long = data.size.toLong()

        override fun read(position: Long, count: Int): ByteArray {
            if (position < 0 || position >= data.size) return ByteArray(0)
            val start = position.toInt()
            return data.copyOfRange(start, minOf(data.size, start + count))
        }
    }

    private fun packet(pid: Int, clock: Long? = null): ByteArray {
        val data = ByteArray(PACKET) { 0x55 }
        data[0] = 0x47
        data[1] = (pid shr 8).toByte()
        data[2] = pid.toByte()
        data[3] = if (clock == null) 0x10 else 0x30
        if (clock != null) {
            val ticks = clock and MASK
            data[4] = 7
            data[5] = 0x10
            for (index in 0 until 4) data[6 + index] = (ticks shr (25 - index * 8)).toByte()
            data[10] = ((ticks and 1) shl 7 or 0x7E).toByte()
            data[11] = 0
        }
        return data
    }

    /** Je Gruppe ein Paket mit Zeitmarke und neun ohne. Zwischen zwei Gruppen vergehen 40 ms. */
    private fun groups(count: Int, firstClock: Long = 1_000_000): ByteArray {
        val plain = packet(VIDEO)
        val result = ByteArray(count * GROUP)
        for (group in 0 until count) {
            packet(VIDEO, firstClock + group * TICKS).copyInto(result, group * GROUP)
            for (other in 1 until 10) plain.copyInto(result, group * GROUP + other * PACKET)
        }
        return result
    }

    private fun stuffing(packets: Int): ByteArray {
        val single = packet(0x1FFF)
        return ByteArray(packets * PACKET) { single[it % PACKET] }
    }

    private fun garbage(size: Int) = ByteArray(size) { (it * 31 % 251).toByte() }

    private fun index(data: ByteArray): SeekIndex? = TsIndexer(Bytes(data)).build()

    /** Jede Sprungstelle muss auf einem Paket mit Zeitmarke liegen und dessen Zeit nennen. */
    private fun checkPoints(index: SeekIndex, lead: Int = 0) {
        assertEquals(0L, index.positions[0])
        assertEquals(0L, index.timesUs[0])
        for (point in 1 until index.size) {
            val offset = index.positions[point] - lead
            assertEquals(0L, offset % GROUP)
            assertEquals(offset / GROUP * 40_000, index.timesUs[point])
            assertTrue(index.timesUs[point] > index.timesUs[point - 1])
        }
    }

    @Test
    fun `gewöhnliche Datei`() {
        val index = index(groups(3_000))!!
        checkPoints(index)
        assertTrue("Stellen: ${index.size}", index.size in 500..602)
        assertEquals(2_999 * 40_000L, index.durationUs)
    }

    @Test
    fun `keine Lücke ist länger als 15 Sekunden`() {
        // Der zweite Teil hat eine sehr niedrige Datenrate: Je Gruppe vergehen zwei Sekunden.
        val sparse = ByteArray(300 * GROUP)
        for (group in 0 until 300) {
            packet(VIDEO, 1_000_000 + 1_000 * TICKS + group * 180_000L).copyInto(sparse, group * GROUP)
            for (other in 1 until 10) packet(VIDEO).copyInto(sparse, group * GROUP + other * PACKET)
        }
        val index = TsIndexer(Bytes(groups(1_000) + sparse), places = 20).build()!!
        val widest = index.timesUs.toList().zipWithNext { before, after -> after - before }.maxOrNull()!!
        assertTrue("Größte Lücke: $widest", widest <= 15_000_000)
        assertEquals(1_000 * 40_000L + 299 * 2_000_000L, index.durationUs)
    }

    @Test
    fun `ein Rest vor dem ersten Paket stört nicht`() {
        val index = index(garbage(50) + groups(500))!!
        checkPoints(index, lead = 50)
        assertEquals(499 * 40_000L, index.durationUs)
    }

    @Test
    fun `Füllpakete an Anfang und Ende`() {
        // Mehr als die gut 112 KB, in denen Media3 von sich aus sucht.
        val lead = stuffing(1_500)
        val index = index(lead + groups(1_000) + stuffing(1_500))!!
        checkPoints(index, lead.size)
        assertEquals(999 * 40_000L, index.durationUs)
    }

    @Test
    fun `Datenmüll am Ende`() {
        for (tail in listOf(garbage(400_000), ByteArray(3_000_000))) {
            val index = index(groups(1_000) + tail)!!
            checkPoints(index)
            assertEquals(999 * 40_000L, index.durationUs)
        }
    }

    @Test
    fun `Datenmüll in der Mitte`() {
        val first = groups(500)
        val data = first + garbage(300_001) + groups(500, firstClock = 1_000_000 + 500 * TICKS)
        val index = index(data)!!
        assertEquals(999 * 40_000L, index.durationUs)
        assertTrue(index.positions.last() > first.size + 300_001)
    }

    @Test
    fun `Überlauf der Zeitmarke`() {
        val index = index(groups(2_000, firstClock = MASK - 1_000 * TICKS))!!
        checkPoints(index)
        assertEquals(1_999 * 40_000L, index.durationUs)
    }

    @Test
    fun `nach einem Rücksprung zählt nur der Teil davor`() {
        val first = groups(1_500, firstClock = 90_000_000)
        val index = index(first + groups(1_500, firstClock = 0))!!
        checkPoints(index)
        assertTrue(index.size > 50)
        assertTrue(index.positions.last() < first.size)
        assertNull(index.durationUs)
    }

    @Test
    fun `Zeitmarken anderer Spuren zählen nicht`() {
        val data = groups(1_000)
        // Eine zweite Spur mit ganz anderer Uhr, jeweils in der Mitte der Gruppe.
        for (group in 0 until 1_000) packet(0x200, 5_000_000_000 - group).copyInto(data, group * GROUP + 5 * PACKET)
        val index = index(data)!!
        checkPoints(index)
        assertEquals(999 * 40_000L, index.durationUs)
    }

    @Test
    fun `andere Dateien werden abgelehnt`() {
        assertNull(index(ByteArray(0)))
        assertNull(index(garbage(100_000)))
        assertNull(index(groups(1)))
        // Pakete ganz ohne Zeitmarke.
        assertNull(index(stuffing(2_000)))
    }

    @Test
    fun `jede Kürzung ist harmlos`() {
        val data = groups(3)
        for (length in 0..data.size step 7) index(data.copyOf(length))
    }

    @Test
    fun `nach einem Abbruch bleibt die Dauer unbekannt`() {
        val data = groups(1_000)
        for (limit in 0..60) {
            var calls = 0
            assertNull(TsIndexer(Bytes(data)) { ++calls > limit }.build()?.durationUs)
        }
        var calls = 0
        assertNotNull(TsIndexer(Bytes(data)) { ++calls > 60 }.build())
    }

    private companion object {
        const val PACKET = 188
        const val GROUP = PACKET * 10
        const val TICKS = 3_600L
        const val VIDEO = 0x100
        const val MASK = (1L shl 33) - 1
    }
}
