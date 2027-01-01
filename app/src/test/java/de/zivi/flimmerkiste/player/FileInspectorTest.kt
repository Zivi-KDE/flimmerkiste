package de.zivi.flimmerkiste.player

import de.zivi.flimmerkiste.data.WatchLogic
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FileInspectorTest : Mp4TestBytes() {
    private fun inspect(data: ByteArray): FileFacts = FileInspector(Bytes(data)).inspect()

    private val piece = fragment(box("traf", trackHeader(1), startTime(0), plainRun(25)))
    private val head = start + box("moov", track(1, 1_000), box("mvex", defaults(1, 40)))

    @Test
    fun `erkennt das Format an den ersten Bytes`() {
        val packets = ByteArray(188 * 10) { if (it % 188 == 0) 0x47 else 0x55 }
        assertEquals(ContainerKind.MPEG_TS, inspect(packets).kind)
        assertEquals(ContainerKind.MATROSKA, inspect(int(0x1A45DFA3L) + ByteArray(30)).kind)
        assertEquals(ContainerKind.FLV, inspect(name("FLV") + ByteArray(30)).kind)
        assertEquals(ContainerKind.AVI, inspect(name("RIFF") + int(0) + name("AVI ") + ByteArray(30)).kind)
        assertEquals(ContainerKind.UNKNOWN, inspect(name("RIFF") + int(0) + name("WAVE") + ByteArray(30)).kind)
        assertEquals(ContainerKind.UNKNOWN, inspect(ByteArray(0)).kind)
        assertNull(inspect(packets).boxes)
    }

    @Test
    fun `unterscheidet MP4 und zählt die Boxen`() {
        val plain = inspect(start + box("moov", track(1, 1_000)) + media)
        assertEquals(ContainerKind.MP4, plain.kind)
        assertEquals(BoxCounts(0, 0, 0, isComplete = true), plain.boxes)

        val table = box("sidx", ByteArray(24))
        val pieces = inspect(head + table + piece + media + table + piece + media + box("mfra", ByteArray(8)))
        assertEquals(ContainerKind.FRAGMENTED_MP4, pieces.kind)
        assertEquals(BoxCounts(2, 2, 1, isComplete = true), pieces.boxes)
    }

    @Test
    fun `meldet unlesbare Reste`() {
        val facts = inspect(head + piece + media + int(4) + name("moof") + ByteArray(50))
        assertEquals(BoxCounts(1, 0, 0, isComplete = false), facts.boxes)
    }

    @Test
    fun `zeigt die ersten 16 Bytes`() {
        assertEquals("1A 45 DF A3 00 00 00 00 00 00 00 00 00 00 00 00", inspect(int(0x1A45DFA3L) + ByteArray(30)).head)
        assertEquals("00 FF", inspect(byteArrayOf(0, -1)).head)
    }
}

class PendingSeekTest {
    @Test
    fun `mehrere Schritte zählen zusammen`() {
        val seek = PendingSeek()
        assertTrue(seek.isEmpty)
        assertEquals(5_000L, seek.resolve(5_000, null))
        repeat(3) { seek.add(10_000) }
        assertFalse(seek.isEmpty)
        assertEquals(35_000L, seek.resolve(5_000, null))
        assertEquals(20_000L, seek.resolve(5_000, 20_000))
    }

    @Test
    fun `eine feste Stelle ersetzt frühere Schritte`() {
        val seek = PendingSeek()
        seek.add(10_000)
        seek.set(60_000)
        seek.add(-10_000)
        assertEquals(50_000L, seek.resolve(5_000, null))
        seek.clear()
        seek.add(-10_000)
        assertEquals(0L, seek.resolve(5_000, null))
    }

    @Test
    fun `nach dem Neuöffnen geht die gespeicherte Stelle vor`() {
        assertEquals(598_000L, WatchLogic.positionAfterReopening(savedMs = 600_000, positionMs = 12_000, rewindMs = 2_000))
        assertEquals(700_000L, WatchLogic.positionAfterReopening(savedMs = 600_000, positionMs = 700_000, rewindMs = 2_000))
        assertEquals(12_000L, WatchLogic.positionAfterReopening(savedMs = 0, positionMs = 12_000, rewindMs = 2_000))
        // Nie hinter das zurück, was gerade läuft.
        assertEquals(599_000L, WatchLogic.positionAfterReopening(savedMs = 600_000, positionMs = 599_000, rewindMs = 2_000))
    }
}
