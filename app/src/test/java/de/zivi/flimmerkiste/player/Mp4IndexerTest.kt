package de.zivi.flimmerkiste.player

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Mp4IndexerTest : Mp4TestBytes() {
    private class Video(val data: ByteArray, val fragments: LongArray)

    // Spur 1 ist das Bild, Spur 2 der Ton. Beide zählen in Millisekunden, ein Eintrag dauert 40 ms.
    private val head = start + box(
        "moov",
        box("mvhd", ByteArray(100)),
        track(1, 1_000),
        track(2, 1_000, "soun"),
        box("mvex", defaults(1, 40), defaults(2, 40)),
    )

    /** Hängt alles aneinander und merkt sich, wo die Stücke beginnen. */
    private fun video(parts: List<ByteArray>, head: ByteArray = this.head): Video {
        var data = head
        val fragments = ArrayList<Long>()
        for (part in parts) {
            if (String(part, 4, 4, Charsets.ISO_8859_1) == "moof") fragments += data.size.toLong()
            data += part
        }
        return Video(data, fragments.toLongArray())
    }

    private fun run(samples: Int, isKeyFrame: Boolean): ByteArray =
        box("trun", int(0x5), int(samples.toLong()), int(0), int(if (isKeyFrame) KEY_FRAME else OTHER_FRAME))

    private fun picture(at: Long, samples: Int = 125, isKeyFrame: Boolean = true): ByteArray =
        box("traf", trackHeader(1), startTime(at), run(samples, isKeyFrame))

    private fun sound(at: Long, samples: Int = 125): ByteArray =
        box("traf", trackHeader(2), startTime(at), run(samples, isKeyFrame = true))

    /** Bild und Ton zusammen in einem Stück von fünf Sekunden. */
    private fun both(at: Long): ByteArray = fragment(picture(at), sound(at))

    private fun sidx(firstOffset: Long, vararg sizes: Long): ByteArray = box(
        "sidx",
        int(0), int(1), int(1_000), int(0), int(firstOffset), int(sizes.size.toLong()),
        join(sizes.map { int(it) + int(5_000) + int(0) }),
    )

    private fun mfra(): ByteArray {
        val table = box("tfra", ByteArray(40))
        return box("mfra", table, box("mfro", int(0), int(table.size + 24L)))
    }

    private fun index(data: ByteArray): SeekIndex? = Mp4Indexer(Bytes(data)).build()

    private fun check(video: Video, isForced: Boolean = false) {
        val index = Mp4Indexer(Bytes(video.data), isForced).build()!!
        assertArrayEquals(video.fragments, index.positions)
        assertArrayEquals(longArrayOf(0, 5_000_000, 10_000_000), index.timesUs)
        assertEquals(15_000_000L, index.durationUs)
    }

    // Dateien ohne brauchbare Tabelle

    @Test
    fun `Stücke ohne Tabelle`() {
        check(video(listOf(0L, 5_000L, 10_000L).flatMap { listOf(both(it), media) }))
    }

    @Test
    fun `Tabelle vor jedem Stück`() {
        val parts = listOf(0L, 5_000L, 10_000L).flatMap {
            val fragment = both(it)
            val size = fragment.size + media.size.toLong()
            val second = sidx(0, size)
            listOf(sidx(second.size.toLong(), size), second, fragment, media)
        }
        check(video(parts + mfra()))
    }

    @Test
    fun `aneinandergehängte HLS-Stücke`() {
        val parts = listOf(0L, 5_000L, 10_000L).flatMap {
            val fragment = both(it)
            val table = sidx(0, fragment.size + media.size.toLong())
            listOf(box("styp", name("msdh"), int(0)), table, table, fragment, media)
        }
        check(video(parts))
    }

    // Dateien, mit denen Media3 selbst zurechtkommt

    @Test
    fun `eine Tabelle am Anfang bleibt bei Media3`() {
        val parts = listOf(0L, 5_000L, 10_000L).flatMap { listOf(both(it), media) }
        val sizes = LongArray(3) { parts[it * 2].size + media.size.toLong() }
        val second = sidx(0, *sizes)
        val tables = listOf(sidx(second.size.toLong(), *sizes), second)
        assertNull(index(video(tables + parts + mfra()).data))
        assertNull(index(video(tables + parts).data))

        // Auch wenn die Größen nicht alles abdecken, etwa weil sie nur für eine Spur gelten.
        val small = sidx(0, 100, 100, 100)
        assertNull(index(video(listOf(small, small) + parts + mfra()).data))
    }

    @Test
    fun `die Tabelle am Anfang erspart den Durchlauf`() {
        val large = box("mdat", ByteArray(100_000))
        val parts = List(20) { listOf(both(it * 5_000L), large) }.flatten()
        val table = sidx(0, *LongArray(20) { parts[it * 2].size + large.size.toLong() })
        val source = Bytes(video(listOf(table) + parts).data)
        assertNull(Mp4Indexer(source).build())
        assertTrue("gelesen: ${source.bytesRead}", source.bytesRead < 50_000)
    }

    @Test
    fun `eine Tabelle am Ende bleibt bei Media3`() {
        val parts = listOf(0L, 5_000L, 10_000L).flatMap { listOf(both(it), media) }
        assertNull(index(video(parts + mfra()).data))
        // Steht dahinter noch etwas, findet sie erst der Durchlauf.
        assertNull(index(video(parts + mfra() + box("free", ByteArray(30))).data))
    }

    @Test
    fun `erzwungen zählt eine unpassende Tabelle nicht`() {
        val parts = listOf(0L, 5_000L, 10_000L).flatMap { listOf(both(it), media) }
        // Die Tabelle am Ende nennt eine Spur, die es nicht gibt.
        val foreign = box("tfra", int(0), int(99), int(0), int(0))
        val table = box("mfra", foreign, box("mfro", int(0), int(foreign.size + 24L)))
        val atEnd = video(parts + table)
        assertNull(index(atEnd.data))
        check(atEnd, isForced = true)
        // Ebenso eine am Anfang, die angeblich alles abdeckt.
        val sizes = LongArray(3) { parts[it * 2].size + media.size.toLong() }
        check(video(listOf(sidx(0, *sizes)) + parts), isForced = true)
        // Ohne Stücke gibt es auch erzwungen nichts.
        val plain = start + box("moov", track(1, 1_000)) + media
        assertNull(Mp4Indexer(Bytes(plain), isForced = true).build())
    }

    @Test
    fun `gewöhnliche Dateien werden sofort abgelehnt`() {
        val moov = box("moov", box("mvhd", ByteArray(100)), track(1, 1_000), track(2, 1_000, "soun"))
        val source = Bytes(start + moov + box("mdat", ByteArray(400_000)) + box("free", ByteArray(100_000)))
        assertNull(Mp4Indexer(source).build())
        assertTrue("gelesen: ${source.bytesRead}", source.bytesRead < 50_000)
        // Ebenso mit dem Kopf am Ende.
        assertNull(index(start + media + moov))
    }

    @Test
    fun `andere Dateien werden abgelehnt`() {
        assertNull(index(ByteArray(0)))
        assertNull(index(ByteArray(5)))
        assertNull(index(ByteArray(2_000) { (it * 31 % 251).toByte() }))
        assertNull(index(head))
        assertNull(index(box("RIFF", ByteArray(20)) + video(listOf(both(0), media)).data))
    }

    // Auswahl der Sprungstellen

    @Test
    fun `Stücke ohne Schlüsselbild am Anfang zählen nicht`() {
        val video = video(
            listOf(
                fragment(picture(0)), media,
                fragment(picture(5_000, isKeyFrame = false)), media,
                fragment(picture(10_000)), media,
            ),
        )
        val index = index(video.data)!!
        assertArrayEquals(longArrayOf(0, 10_000_000), index.timesUs)
        assertArrayEquals(longArrayOf(video.fragments[0], video.fragments[2]), index.positions)
        assertEquals(15_000_000L, index.durationUs)
    }

    @Test
    fun `ohne jedes Schlüsselbild zählen alle Stücke`() {
        val parts = listOf(0L, 5_000L, 10_000L).flatMap { listOf(fragment(picture(it, isKeyFrame = false)), media) }
        check(video(parts))
    }

    @Test
    fun `Merkmale gelten vom Bild über das Stück bis zum Kopf`() {
        // Vorgabe im Kopf: kein Schlüsselbild.
        val strict = start + box("moov", track(1, 1_000), box("mvex", defaults(1, 40, OTHER_FRAME)))
        val plain = plainRun(25)
        val fromHead = box("traf", trackHeader(1), startTime(1_000), plain)
        // Im tfhd stehen Dauer, Größe und Merkmale.
        val header = box("tfhd", int(0x020038), int(1), int(40), int(7), int(KEY_FRAME))
        val fromFragment = box("traf", header, startTime(2_000), plain)
        // Je Bild Dauer, Größe, Merkmale und Versatz.
        fun own(flags: Long) = box(
            "trun", int(0xF01), int(2), int(0),
            int(500), int(7), int(flags), int(0),
            int(500), int(7), int(OTHER_FRAME), int(0),
        )
        val keyFrame = box("traf", trackHeader(1), startTime(3_000), own(KEY_FRAME))
        val noKeyFrame = box("traf", header, startTime(4_000), own(OTHER_FRAME))
        val trafs = listOf(picture(0, samples = 25), fromHead, fromFragment, keyFrame, noKeyFrame)
        val index = index(video(trafs.flatMap { listOf(fragment(it), media) }, strict).data)!!
        assertArrayEquals(longArrayOf(0, 2_000_000, 3_000_000), index.timesUs)
        assertEquals(5_000_000L, index.durationUs)
    }

    @Test
    fun `Startzeit mit 32 und 64 Bit`() {
        val timed = start + box("moov", track(1, 90_000), box("mvex", defaults(1, 90_000)))
        val late = 90_000L * 100_000
        val parts = listOf(
            fragment(box("traf", trackHeader(1), startTime(0xFFFFFFF0L), plainRun(1))), media,
            fragment(box("traf", trackHeader(1), box("tfdt", int(VERSION_1), long(late)), plainRun(2))), media,
        )
        val index = index(video(parts, timed).data)!!
        assertArrayEquals(longArrayOf(0xFFFFFFF0L * 100 / 9, 100_000_000_000), index.timesUs)
        assertEquals(100_002_000_000L, index.durationUs)
    }

    @Test
    fun `ohne Bildspur zählt die erste Spur`() {
        val onlySound = start + box("moov", track(2, 1_000, "soun"), box("mvex", defaults(2, 40)))
        check(video(listOf(0L, 5_000L, 10_000L).flatMap { listOf(fragment(sound(it)), media) }, onlySound))
    }

    // Bild und Ton in getrennten Stücken

    @Test
    fun `Ton hinter dem Bild verschiebt nichts`() {
        val parts = listOf(0L, 5_000L, 10_000L).flatMap {
            // Der Ton beginnt jeweils einen Hauch später.
            listOf(fragment(picture(it)), media, fragment(sound(it + 20, samples = 124)), media)
        }
        val video = video(parts)
        val index = index(video.data)!!
        assertArrayEquals(LongArray(3) { video.fragments[it * 2] }, index.positions)
        assertEquals(15_000_000L, index.durationUs)
    }

    @Test
    fun `Ton vor dem Bild zieht die Sprungstelle nach vorn`() {
        val parts = listOf(0L, 5_000L, 10_000L).flatMap {
            listOf(fragment(sound(it)), media, fragment(picture(it)), media)
        }
        val video = video(parts)
        val index = index(video.data)!!
        assertArrayEquals(longArrayOf(0, 5_000_000, 10_000_000), index.timesUs)
        assertArrayEquals(LongArray(3) { video.fragments[it * 2] }, index.positions)
    }

    @Test
    fun `lange Tonstücke gelten für mehrere Bilder`() {
        val video = video(
            listOf(
                fragment(sound(0, samples = 250)), media,
                fragment(picture(0)), media,
                fragment(picture(5_000)), media,
                fragment(picture(10_000)), media,
            ),
        )
        val index = index(video.data)!!
        // Ab zehn Sekunden gibt es keinen Ton mehr, auf den zu achten wäre.
        assertArrayEquals(longArrayOf(video.fragments[0], video.fragments[0], video.fragments[3]), index.positions)
    }

    // Beschädigte Dateien und Abbruch

    @Test
    fun `abgeschnittenes letztes Stück`() {
        val whole = listOf(both(0), media, both(5_000), media)
        val last = both(10_000)
        // Mitten in den Daten: Das letzte Stück zählt noch.
        check(video(whole + last + media.copyOf(200)))
        // Mitten in den Kopfdaten: Es zählt das Stück davor.
        val index = index(video(whole + last.copyOf(last.size - 10)).data)!!
        assertEquals(2, index.size)
        assertEquals(10_000_000L, index.durationUs)
    }

    @Test
    fun `nach kaputten Größen bleibt die Dauer unbekannt`() {
        val good = video(listOf(both(0), media, both(5_000), media)).data
        val broken = listOf(
            int(4) + name("moof") + ByteArray(50),
            int(1) + name("mdat") + long(-1) + ByteArray(50),
            int(0x7FFFFFFF) + name("abcd") + ByteArray(50),
            fragment(int(900) + name("traf") + ByteArray(50)) + media,
        )
        for (tail in broken) {
            val index = index(good + tail)
            assertNotNull(index)
            assertEquals(2, index!!.size)
            assertNull(index.durationUs)
        }
        // Mehr Einträge angegeben, als in die Box passen.
        val liar = box("trun", int(0x100), int(3), int(40), int(40))
        assertNull(index(good + fragment(box("traf", trackHeader(1), startTime(10_000), liar)) + media)!!.durationUs)
    }

    @Test
    fun `springt die Zeit zurück, bleibt die Dauer unbekannt`() {
        val index = index(video(listOf(both(0), media, both(5_000), media, both(0), media)).data)!!
        assertArrayEquals(longArrayOf(0, 5_000_000), index.timesUs)
        assertNull(index.durationUs)
    }

    @Test
    fun `jede Kürzung ist harmlos`() {
        val fragment = both(0)
        val table = sidx(0, fragment.size + media.size.toLong())
        val data = video(listOf(table, fragment, media, table, both(5_000), media)).data
        for (length in 0..data.size) index(data.copyOf(length))
    }

    @Test
    fun `ein Abbruch ergibt nie eine zu kurze Dauer`() {
        val data = video(List(10) { listOf(both(it * 5_000L), media) }.flatten()).data
        var hasPartial = false
        var limit = 0
        while (true) {
            var calls = 0
            val index = Mp4Indexer(Bytes(data)) { ++calls > limit }.build()
            val duration = index?.durationUs
            if (index != null && duration == null) hasPartial = true
            if (duration != null) {
                assertEquals(50_000_000L, duration)
                assertEquals(10, index?.size)
                break
            }
            limit++
            assertTrue("kein Ergebnis", limit < 10_000)
        }
        assertTrue(hasPartial)
    }

    @Test
    fun `Bild und Ton werden nicht gelesen`() {
        val large = box("mdat", ByteArray(400_000))
        val source = Bytes(video(List(5) { listOf(both(it * 5_000L), large) }.flatten()).data)
        assertEquals(25_000_000L, Mp4Indexer(source).build()!!.durationUs)
        assertTrue("gelesen: ${source.bytesRead}", source.bytesRead < 200_000)
    }

    private companion object {
        const val KEY_FRAME = 0x02000000L
        const val OTHER_FRAME = 0x01010000L
    }
}
