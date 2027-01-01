package de.zivi.flimmerkiste.skip

import de.zivi.flimmerkiste.player.ByteSource
import de.zivi.flimmerkiste.player.RecordingPause
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SkipRulesTest {
    private fun segment(kind: SkipKind, start: Long, end: Long, source: SkipSource = SkipSource.SOUND) =
        SkipSegment(kind, start, end, source)

    @Test
    fun `Hand geht vor Kapitel vor Ton`() {
        val sound = listOf(segment(SkipKind.INTRO, 1_000, 40_000), segment(SkipKind.RECAP, 50_000, 90_000))
        val chapters = listOf(segment(SkipKind.INTRO, 2_000, 41_000, SkipSource.CHAPTER))
        val merged = SkipRules.merge(mapOf(SkipKind.RECAP to SkipMark(5_000, 9_000)), chapters, sound, 0)
        assertEquals(listOf(SkipSource.CHAPTER, SkipSource.HAND), merged.map { it.source })
        assertEquals(5_000, merged.last().startMs)
        assertTrue(SkipRules.merge(mapOf(SkipKind.INTRO to SkipMark(off = true)), chapters, sound, 0).none { it.kind == SkipKind.INTRO })
        // Ein halb fertiger Eintrag schaltet den Fund nicht ab.
        assertEquals(2, SkipRules.merge(mapOf(SkipKind.INTRO to SkipMark(startMs = 7_000)), chapters, sound, 0).size)
    }

    @Test
    fun `Ende wird auf die Dauer begrenzt`() {
        val merged = SkipRules.merge(emptyMap(), emptyList(), listOf(segment(SkipKind.CREDITS, 90_000, 130_000)), 100_000)
        assertEquals(100_000, merged.single().endMs)
        assertTrue(merged.single().reachesEnd)
        assertTrue(SkipRules.merge(emptyMap(), emptyList(), listOf(segment(SkipKind.CREDITS, 120_000, 130_000)), 100_000).isEmpty())
    }

    @Test
    fun `Knopf steht nur innerhalb der Stelle und nur wenn er etwas bringt`() {
        val intro = segment(SkipKind.INTRO, 10_000, 40_000)
        assertNull(SkipRules.active(listOf(intro), 9_999))
        assertEquals(intro, SkipRules.active(listOf(intro), 10_000))
        assertNull(SkipRules.active(listOf(intro), 39_000))
        assertFalse(SkipRules.isUseful(intro, canSeek = false, hasNext = true))
        val end = segment(SkipKind.CREDITS, 1, 2).copy(reachesEnd = true)
        assertTrue(SkipRules.isUseful(end, canSeek = false, hasNext = true))
        assertFalse(SkipRules.isUseful(end, canSeek = true, hasNext = false))
        assertFalse(SkipRules.skipsAlone(end))
    }

    @Test
    fun `Marken von Hand`() {
        val length = 1_000_000L
        assertEquals(SkipMark(0, 30_000), SkipRules.mark(SkipKind.INTRO, null, 30_000, isStart = false, length))
        assertEquals(SkipMark(900_000, length), SkipRules.mark(SkipKind.CREDITS, null, 900_000, isStart = true, length))
        val open = SkipRules.mark(SkipKind.INTRO, SkipMark(off = true), 12_000, isStart = true, length)
        assertEquals(SkipMark(startMs = 12_000), open)
        assertEquals(SkipMark(12_000, 50_000), SkipRules.mark(SkipKind.INTRO, open, 50_000, isStart = false, length))
        assertEquals(SkipMark(startMs = 60_000), SkipRules.mark(SkipKind.INTRO, SkipMark(12_000, 50_000), 60_000, isStart = true, length))
    }

    @Test
    fun `Kapitelnamen auf Deutsch und Englisch`() {
        val names = mapOf(
            "Intro" to SkipKind.INTRO, "Opening Credits" to SkipKind.INTRO, "Vorspann" to SkipKind.INTRO, "OP" to SkipKind.INTRO,
            "Was bisher geschah" to SkipKind.RECAP, "Previously on" to SkipKind.RECAP, "Rückblick" to SkipKind.RECAP,
            "Abspann" to SkipKind.CREDITS, "End Credits" to SkipKind.CREDITS, "ED" to SkipKind.CREDITS, "Outro" to SkipKind.CREDITS,
            "Vorschau" to SkipKind.PREVIEW, "Kapitel 3" to null, "Die Opernsängerin" to null, "Edgar" to null, "" to null,
        )
        for ((name, kind) in names) assertEquals(name, kind, ChapterRules.kindOf(name))
    }

    @Test
    fun `Kapitel ohne Ende reichen bis zum nächsten`() {
        val found = ChapterRules.segments(
            listOf(Chapter("Abspann", 900_000, null), Chapter("Opening", 0, null), Chapter("Teil 1", 30_000, null), Chapter("Intro", 40_000, 41_000)),
            1_000_000,
        )
        assertEquals(listOf(SkipKind.INTRO to 30_000L, SkipKind.CREDITS to 1_000_000L), found.map { it.kind to it.endMs })
    }

    private class Bytes(private val data: ByteArray) : ByteSource {
        override val size = data.size.toLong()
        override fun read(position: Long, count: Int): ByteArray =
            if (position !in 0 until size) ByteArray(0) else data.copyOfRange(position.toInt(), minOf(size, position + count).toInt())
    }

    private fun number(value: Long, count: Int) = ByteArray(count) { (value shr 8 * (count - 1 - it)).toByte() }
    private fun join(vararg parts: ByteArray) = ByteArrayOutputStream().also { out -> parts.forEach(out::write) }.toByteArray()

    /** EBML-Element mit einer Länge in acht Bytes. */
    private fun element(id: Long, vararg content: ByteArray): ByteArray {
        val body = join(*content)
        val idLength = generateSequence(4) { it - 1 }.first { it == 1 || id shr 8 * (it - 1) != 0L }
        return join(number(id, idLength), number((1L shl 56) or body.size.toLong(), 8), body)
    }

    private fun box(type: String, vararg content: ByteArray) =
        join(*content).let { join(number(it.size + 8L, 4), type.toByteArray(), it) }

    private fun atom(name: String, start: Long, end: Long?) = element(
        0xB6,
        element(0x91, number(start * 1_000_000, 8)),
        end?.let { element(0x92, number(it * 1_000_000, 8)) } ?: ByteArray(0),
        element(0x80, element(0x85, name.toByteArray())),
    )

    @Test
    fun `liest Kapitel aus MKV vor und hinter den Bildern`() {
        val head = element(0x1A45DFA3, number(0, 4))
        val chapters = element(0x1043A770, element(0x45B9, atom("Intro", 1_000, 31_000), atom("Teil Ä", 31_000, null)))
        val front = ChapterReader(Bytes(join(head, element(0x18538067, chapters, element(0x1F43B675, ByteArray(50)))))).read()
        assertEquals(listOf("Intro", "Teil Ä"), front.map { it.title })
        assertEquals(31_000L, front[0].endMs)
        assertNull(front[1].endMs)

        val cluster = element(0x1F43B675, ByteArray(5_000))
        fun seek(offset: Long) = element(0x114D9B74, element(0x4DBB, element(0x53AB, number(0x1043A770, 4)), element(0x53AC, number(offset, 8))))
        val offset = (seek(0).size + cluster.size).toLong()
        val behind = ChapterReader(Bytes(join(head, element(0x18538067, seek(offset), cluster, chapters)))).read()
        assertEquals(1_000L, behind.first().startMs)
        assertTrue(ChapterReader(Bytes(join(head, element(0x18538067, seek(999_999), cluster)))).read().isEmpty())
    }

    @Test
    fun `liest Kapitel aus MP4 in beiden Fassungen`() {
        fun entry(name: String, ms: Long) = join(number(ms * 10_000, 8), byteArrayOf(name.toByteArray().size.toByte()), name.toByteArray())
        for (version in 0..1) {
            val list = join(number(version.toLong() shl 24, 4), if (version == 1) ByteArray(4) else ByteArray(0), byteArrayOf(2), entry("Rückblick", 0), entry("Intro", 42_000))
            val file = join(box("ftyp", ByteArray(8)), box("mdat", ByteArray(300)), box("moov", box("mvhd", ByteArray(20)), box("udta", box("chpl", list))))
            assertEquals(listOf("Rückblick" to 0L, "Intro" to 42_000L), ChapterReader(Bytes(file)).read().map { it.title to it.startMs })
            // Abgeschnitten darf nichts abstürzen.
            for (cut in file.indices step 7) ChapterReader(Bytes(file.copyOf(cut))).read()
        }
    }

    @Test
    fun `Abspann am Bild`() {
        val length = 2_400_000L
        val times = PictureCredits.times(length)
        val text = { time: Long -> FrameLook(time, 0.95f, 0.02f) }
        val scene = { time: Long -> FrameLook(time, 0.4f, 0.3f) }
        val start = length - 90_000
        val found = PictureCredits.find(times.map { if (it >= start) text(it) else scene(it) }, length)!!
        assertEquals(start.toDouble(), found.startMs.toDouble(), 6_000.0)
        assertNull(PictureCredits.find(times.map(scene), length))
        // Nur schwarz ohne Schrift ist eine dunkle Szene, und mitten in der Folge zählt auch Schrift nicht.
        assertNull(PictureCredits.find(times.map { FrameLook(it, 1f, 0f) }, length))
        assertNull(PictureCredits.find(times.map { if (it in start..start + 40_000) text(it) else scene(it) }, length))
    }

    @Test
    fun `Abdrücke überstehen das Speichern`() {
        val directory = Files.createTempDirectory("abdruck").toFile()
        val files = AudioPrintFiles(directory, maxFiles = 2)
        files.write("a", AudioPrint(intArrayOf(1, -5, 0, Int.MIN_VALUE), isWhole = true))
        val read = files.read("a")!!
        assertArrayEquals(intArrayOf(1, -5, 0, Int.MIN_VALUE), read.values)
        assertTrue(read.isWhole)
        directory.listFiles()!!.single().writeBytes(byteArrayOf(1, 2, 3))
        assertNull(files.read("a"))
        for (key in listOf("b", "c", "d")) files.write(key, AudioPrint(intArrayOf(1), false))
        assertEquals(2, directory.listFiles()!!.size)
        directory.deleteRecursively()
    }

    @Test
    fun `nach der Aufnahme geht es nur weiter wenn die App angehalten hat`() {
        val pause = RecordingPause()
        assertTrue(pause.onStarted(willPlay = true))
        assertTrue(pause.onEnded())
        assertFalse(pause.onEnded())
        assertFalse(pause.onStarted(willPlay = false))
        assertFalse(pause.onEnded())
        pause.onStarted(willPlay = true)
        pause.onDecision()
        assertFalse(pause.onEnded())
    }
}
