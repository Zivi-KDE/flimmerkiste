package de.zivi.flimmerkiste.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Mp4DurationReaderTest {
    private class Bytes(private val data: ByteArray) : ByteSource {
        override val size: Long = data.size.toLong()
        var bytesRead = 0
            private set

        override fun read(position: Long, count: Int): ByteArray {
            if (position < 0 || position >= data.size) return ByteArray(0)
            val start = position.toInt()
            return data.copyOfRange(start, minOf(data.size, start + count)).also { bytesRead += it.size }
        }
    }

    // Bausteine einer MP4-Datei

    private fun int(value: Long): ByteArray = ByteArray(4) { (value shr ((3 - it) * 8)).toByte() }

    private fun long(value: Long): ByteArray = ByteArray(8) { (value shr ((7 - it) * 8)).toByte() }

    private fun join(parts: List<ByteArray>): ByteArray = parts.fold(ByteArray(0)) { all, part -> all + part }

    private fun name(type: String): ByteArray = type.toByteArray(Charsets.ISO_8859_1)

    private fun box(type: String, vararg content: ByteArray): ByteArray {
        val data = join(content.toList())
        return int(data.size + 8L) + name(type) + data
    }

    private fun longBox(type: String, vararg content: ByteArray): ByteArray {
        val data = join(content.toList())
        return int(1) + name(type) + long(data.size + 16L) + data
    }

    private fun track(id: Long, timescale: Long): ByteArray = box(
        "trak",
        box("tkhd", int(0), int(0), int(0), int(id), ByteArray(68)),
        box("mdia", box("mdhd", int(0), int(0), int(0), int(timescale), int(0), int(0))),
    )

    /** Version 1 mit Zeitangaben in 64 Bit. */
    private fun longTrack(id: Long, timescale: Long): ByteArray = box(
        "trak",
        box("tkhd", int(VERSION_1), long(0), long(0), int(id), ByteArray(72)),
        box("mdia", box("mdhd", int(VERSION_1), long(0), long(0), int(timescale), long(0), int(0))),
    )

    private fun defaults(id: Long, duration: Long): ByteArray =
        box("trex", int(0), int(id), int(1), int(duration), int(0), int(0))

    private fun fragment(vararg tracks: ByteArray): ByteArray = box("moof", box("mfhd", int(0), int(1)), *tracks)

    private fun trackHeader(id: Long, duration: Long? = null): ByteArray =
        if (duration == null) box("tfhd", int(0x020000), int(id)) else box("tfhd", int(0x020008), int(id), int(duration))

    private fun startTime(ticks: Long): ByteArray = box("tfdt", int(0), int(ticks))

    /** Einträge ohne eigene Dauer, nur mit Größe. */
    private fun plainRun(samples: Int): ByteArray =
        box("trun", int(0x201), int(samples.toLong()), int(0), ByteArray(samples * 4))

    /** Einträge mit Dauer und Größe, dazu Datenversatz und Merkmale des ersten Eintrags. */
    private fun timedRun(vararg durations: Long): ByteArray = box(
        "trun",
        int(0x305),
        int(durations.size.toLong()),
        int(0),
        int(0),
        join(durations.map { int(it) + int(999_999) }),
    )

    private val media = box("mdat", ByteArray(500) { 0x55 })
    private val start = box("ftyp", name("isom"), int(0))
    private val head = start + box("moov", box("mvhd", ByteArray(100)), track(1, 1_000), box("mvex", defaults(1, 40)))

    private fun durationOf(data: ByteArray): Long? = Mp4DurationReader(Bytes(data)).durationMs()

    @Test
    fun `letztes Stück bestimmt die Dauer`() {
        val first = fragment(box("traf", trackHeader(1), startTime(0), plainRun(125)))
        val last = fragment(box("traf", trackHeader(1), startTime(5_000), timedRun(40, 60, 100)))
        assertEquals(5_200L, durationOf(head + first + media + last + media))
    }

    @Test
    fun `ohne eigene Dauer gelten die Vorgaben`() {
        val fromFragment = fragment(box("traf", trackHeader(1, duration = 500), startTime(5_000), plainRun(4)))
        assertEquals(7_000L, durationOf(head + fromFragment + media))

        val fromHead = fragment(box("traf", trackHeader(1), startTime(5_000), plainRun(4)))
        assertEquals(5_160L, durationOf(head + fromHead + media))
    }

    @Test
    fun `Felder vor der Vorgabe werden übersprungen`() {
        val header = box("tfhd", int(0x0B), int(1), long(77), int(1), int(250))
        assertEquals(1_000L, durationOf(head + fragment(box("traf", header, startTime(0), plainRun(4))) + media))
    }

    @Test
    fun `mehrere Läufe zählen zusammen`() {
        val last = fragment(box("traf", trackHeader(1), startTime(1_000), timedRun(100), plainRun(5), timedRun(50, 50)))
        assertEquals(1_400L, durationOf(head + last + media))
    }

    @Test
    fun `viele Einträge werden in Blöcken gelesen`() {
        val last = fragment(box("traf", trackHeader(1), startTime(0), timedRun(*LongArray(10_000) { 7 })))
        assertEquals(70_000L, durationOf(head + last + media))
    }

    @Test
    fun `Größen und Zeiten mit 64 Bit`() {
        val longHead = start + longBox(
            "moov",
            longTrack(1, 90_000),
            box("mvex", defaults(1, 90_000)),
        )
        val late = box("tfdt", int(VERSION_1), long(90_000L * 100_000))
        val first = fragment(box("traf", trackHeader(1), startTime(0), plainRun(1)))
        val last = longBox("moof", box("traf", trackHeader(1), late, plainRun(2)))
        val data = longHead + first + longBox("mdat", ByteArray(500)) + last + longBox("mdat", ByteArray(500))
        assertEquals(100_002_000L, durationOf(data))
    }

    @Test
    fun `Größe 0 reicht bis zum Dateiende`() {
        val last = fragment(box("traf", trackHeader(1), startTime(3_000), plainRun(25)))
        assertEquals(4_000L, durationOf(head + last + int(0) + name("mdat") + ByteArray(500)))
    }

    @Test
    fun `Spuren haben eigene Zeitmaße`() {
        val two = start + box(
            "moov",
            track(1, 1_000),
            track(2, 48_000),
            box("mvex", defaults(1, 40), defaults(2, 1_024)),
        )
        val video = fragment(box("traf", trackHeader(1), startTime(9_000), plainRun(25)))
        // Der Ton liegt in einem eigenen Stück und endet früher.
        val audio = fragment(box("traf", trackHeader(2), startTime(48_000L * 9), timedRun(24_000)))
        assertEquals(10_000L, durationOf(two + video + media + audio + media))
    }

    @Test
    fun `abgeschnittene Datei`() {
        val first = fragment(box("traf", trackHeader(1), startTime(0), plainRun(125)))
        val last = fragment(box("traf", trackHeader(1), startTime(5_000), plainRun(25)))
        // Mitten in den Daten: Das letzte Stück ist noch lesbar.
        assertEquals(6_000L, durationOf(head + first + media + last + media.copyOf(200)))
        // Mitten in den Kopfdaten: Es zählt das Stück davor.
        assertEquals(5_000L, durationOf(head + first + media + last.copyOf(last.size - 10)))
        // Nur noch ein Rest, der für keine Box reicht.
        assertEquals(5_000L, durationOf(head + first + media + last.copyOf(5)))
        // Schon der Kopf fehlt teilweise.
        assertNull(durationOf(head.copyOf(head.size - 10)))
    }

    @Test
    fun `ohne Stücke gibt es keine Dauer`() {
        assertNull(durationOf(head))
        assertNull(durationOf(head + media))
        // Eine gewöhnliche MP4-Datei ohne mvex.
        assertNull(durationOf(start + box("moov", track(1, 1_000)) + media))
    }

    @Test
    fun `andere Dateien werden abgelehnt`() {
        assertNull(durationOf(ByteArray(0)))
        assertNull(durationOf(ByteArray(5)))
        assertNull(durationOf(ByteArray(2_000) { (it * 31 % 251).toByte() }))
        val fragment = fragment(box("traf", trackHeader(1), startTime(5_000), plainRun(25)))
        assertNull(durationOf(box("RIFF", ByteArray(20)) + head + fragment + media))
    }

    @Test
    fun `kaputte Größen liefern keine falsche Dauer`() {
        val good = head + fragment(box("traf", trackHeader(1), startTime(0), plainRun(25))) + media
        // Kleiner als der eigene Kopf.
        assertNull(durationOf(good + int(4) + name("moof") + ByteArray(50)))
        // 64-Bit-Größe, die als negative Zahl ankommt.
        assertNull(durationOf(good + int(1) + name("mdat") + long(-1) + ByteArray(50)))
        // Unbekannte Box, die weit über das Dateiende hinausreicht.
        assertNull(durationOf(good + int(0x7FFFFFFF) + name("abcd") + ByteArray(50)))
        // Mehr Einträge angegeben, als in die Box passen.
        val liar = box("trun", int(0x100), int(3), int(40), int(40))
        assertNull(durationOf(head + fragment(box("traf", trackHeader(1), startTime(0), liar)) + media))
        // Eine Anzahl, die jede Rechnung sprengen würde.
        val huge = box("trun", int(0), int(0xFFFFFFFFL))
        assertNull(durationOf(head + fragment(box("traf", trackHeader(1), startTime(0), huge)) + media))
        // Eine unsinnige Startzeit.
        val never = box("tfdt", int(VERSION_1), long(Long.MAX_VALUE))
        assertNull(durationOf(head + fragment(box("traf", trackHeader(1), never, plainRun(1))) + media))
    }

    @Test
    fun `Bild und Ton werden nicht gelesen`() {
        val large = box("mdat", ByteArray(400_000))
        val fragment = fragment(box("traf", trackHeader(1), startTime(1_000), plainRun(25)))
        val source = Bytes(head + fragment + large + fragment + large)
        assertEquals(2_000L, Mp4DurationReader(source).durationMs())
        assertTrue("gelesen: ${source.bytesRead}", source.bytesRead < 2_000)
    }

    @Test
    fun `Abbruch liefert nichts`() {
        val fragment = fragment(box("traf", trackHeader(1), startTime(1_000), plainRun(25)))
        var calls = 0
        val reader = Mp4DurationReader(Bytes(head + fragment + media + fragment + media)) { ++calls > 12 }
        assertNull(reader.durationMs())
    }

    private companion object {
        const val VERSION_1 = 0x01000000L
    }
}
