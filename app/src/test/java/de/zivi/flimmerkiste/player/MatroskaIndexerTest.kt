package de.zivi.flimmerkiste.player

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MatroskaIndexerTest {
    private class Bytes(private val data: ByteArray) : ByteSource {
        override val size: Long = data.size.toLong()

        override fun read(position: Long, count: Int): ByteArray {
            if (position < 0 || position >= data.size) return ByteArray(0)
            val start = position.toInt()
            return data.copyOfRange(start, minOf(data.size, start + count))
        }
    }

    private class Video(val data: ByteArray, val positions: LongArray)

    // Bausteine einer MKV-Datei

    private fun idBytes(id: Long): ByteArray =
        (3 downTo 0).map { (id shr (it * 8)).toByte() }.dropWhile { it == 0.toByte() }.toByteArray()

    private fun number(value: Long): ByteArray = ByteArray(8) { (value shr ((7 - it) * 8)).toByte() }

    private fun element(id: Long, content: ByteArray, isUnknown: Boolean = false): ByteArray {
        val length = if (isUnknown) {
            UNKNOWN_LENGTH
        } else {
            number(content.size.toLong()).also { it[0] = 1 }
        }
        return idBytes(id) + length + content
    }

    private val filler = ByteArray(3_000) { (it % 23 + 100).toByte() }

    private fun cluster(
        ticks: Long,
        isUnknown: Boolean = false,
        payload: ByteArray = filler,
        before: ByteArray = ByteArray(0),
    ): ByteArray {
        // Spur 1, 500 Takte nach dem Anfang des Clusters.
        val block = byteArrayOf(0x81.toByte(), 0x01, 0xF4.toByte(), 0) + payload
        return element(CLUSTER, before + element(TIMESTAMP, number(ticks)) + element(SIMPLE_BLOCK, block), isUnknown)
    }

    private fun info(scale: Long? = null): ByteArray =
        element(INFO, if (scale == null) ByteArray(0) else element(TIMESTAMP_SCALE, number(scale)))

    private fun video(head: ByteArray, clusters: List<ByteArray>, tail: ByteArray = ByteArray(0)): Video {
        var data = element(EBML, element(0x4286, number(1))) + idBytes(SEGMENT) + UNKNOWN_LENGTH + head
        val positions = clusters.map { cluster ->
            data.size.toLong().also { data += cluster }
        }
        return Video(data + tail, positions.toLongArray())
    }

    private fun seekHead(cuesPosition: Long): ByteArray =
        element(SEEK_HEAD, element(SEEK, element(SEEK_ID, idBytes(CUES)) + element(SEEK_POSITION, number(cuesPosition))))

    private fun cues() = element(CUES, element(0xBB, element(0xB3, number(0))))

    private fun index(data: ByteArray) = MatroskaIndexer(Bytes(data)).build()

    private fun seconds(count: Int) = LongArray(count) { it * 1_000_000L }

    // Tests

    @Test
    fun findsClustersWithKnownLength() {
        val video = video(info(), List(20) { cluster(it * 1000L) })
        val index = index(video.data)!!
        assertArrayEquals(video.positions, index.positions)
        assertArrayEquals(seconds(20), index.timesUs)
        assertEquals(19_500_000L, index.durationUs)
    }

    @Test
    fun findsClustersWithUnknownLength() {
        val video = video(info(), List(20) { cluster(it * 1000L, isUnknown = true) })
        val index = index(video.data)!!
        assertArrayEquals(video.positions, index.positions)
        assertArrayEquals(seconds(20), index.timesUs)
        assertEquals(19_500_000L, index.durationUs)
    }

    @Test
    fun respectsTimestampScale() {
        val video = video(info(scale = 500_000), List(4) { cluster(it * 2000L) })
        val index = index(video.data)!!
        assertArrayEquals(seconds(4), index.timesUs)
        assertEquals(3_250_000L, index.durationUs)
    }

    @Test
    fun acceptsVoidAndChecksumBeforeTimestamp() {
        val before = element(CRC, ByteArray(4)) + element(VOID, ByteArray(40))
        val video = video(info(), List(5) { cluster(it * 1000L, before = before) })
        assertArrayEquals(video.positions, index(video.data)!!.positions)
    }

    @Test
    fun ignoresClusterIdInsidePictureData() {
        val payload = filler + idBytes(CLUSTER) + filler
        val video = video(info(), List(10) { cluster(it * 1000L, payload = payload) })
        assertArrayEquals(video.positions, index(video.data)!!.positions)
    }

    @Test
    fun ignoresWholeClusterInsidePictureDataWithWrongTime() {
        // Sieht vollständig echt aus. Nur die Zeit passt nicht in die Reihe.
        val forged = filler + cluster(900_000, isUnknown = true) + filler
        val clusters = List(20) { if (it == 5) cluster(5000, payload = forged) else cluster(it * 1000L) }
        val video = video(info(), clusters)
        val index = index(video.data)!!
        assertArrayEquals(video.positions, index.positions)
        assertArrayEquals(seconds(20), index.timesUs)
    }

    @Test
    fun handlesTruncatedFile() {
        val video = video(info(), List(20) { cluster(it * 1000L) })
        val index = index(video.data.copyOf((video.positions[12] + 200).toInt()))!!
        assertArrayEquals(seconds(13), index.timesUs)
        assertEquals(12_500_000L, index.durationUs)
    }

    @Test
    fun everyTruncationIsHarmless() {
        val data = video(info(), List(2) { cluster(it * 1000L, payload = ByteArray(20)) }).data
        for (length in 0..data.size) index(data.copyOf(length))
    }

    @Test
    fun emptyAndForeignFilesHaveNoIndex() {
        assertNull(index(ByteArray(0)))
        assertNull(index(ByteArray(5_000) { it.toByte() }))
        assertNull(index(video(info(), emptyList()).data))
        assertNull(index(video(info(), listOf(cluster(0))).data))
    }

    @Test
    fun existingCuesAreLeftAlone() {
        val clusters = List(5) { cluster(it * 1000L) }
        assertNull(index(video(info() + cues(), clusters).data))

        // Cues am Ende, auf die der SeekHead zeigt. Seine Länge hängt nicht von der Position ab.
        val headSize = (seekHead(0) + info()).size
        val cuesPosition = headSize + clusters.sumOf { it.size }.toLong()
        assertNull(index(video(seekHead(cuesPosition) + info(), clusters, tail = cues()).data))
    }

    @Test
    fun forcedIndexIgnoresEmptyCues() {
        // Die Cues sind da, enthalten aber nur Füllung.
        val empty = element(CUES, element(VOID, ByteArray(40)))
        checkForced { clusters ->
            val headSize = (seekHead(0) + info()).size
            val position = headSize + clusters.sumOf { it.size }.toLong()
            video(seekHead(position) + info(), clusters, tail = empty)
        }
        checkForced { clusters -> video(info() + empty, clusters) }
    }

    @Test
    fun forcedIndexHelpsWithoutDuration() {
        // info() enthält nie eine Dauer. Mit Cues hält Media3 die Datei dann trotzdem für nicht springbar.
        checkForced { clusters -> video(info() + cues(), clusters) }
    }

    private fun checkForced(build: (List<ByteArray>) -> Video) {
        val video = build(List(20) { cluster(it * 1000L) })
        assertNull(index(video.data))
        val index = MatroskaIndexer(Bytes(video.data), isForced = true).build()!!
        assertArrayEquals(video.positions, index.positions)
        assertArrayEquals(seconds(20), index.timesUs)
        assertEquals(19_500_000L, index.durationUs)
    }

    @Test
    fun danglingReferenceToCuesDoesNotCount() {
        val video = video(seekHead(10_000_000) + info(), List(5) { cluster(it * 1000L) })
        assertNotNull(index(video.data))
    }

    @Test
    fun readsOnlyPartsOfLargeFiles() {
        val payload = ByteArray(200_000) { (it % 23 + 100).toByte() }
        val data = video(info(), List(50) { cluster(it * 1000L, payload = payload) }).data
        var read = 0L
        val source = object : ByteSource {
            private val bytes = Bytes(data)
            override val size = bytes.size
            override fun read(position: Long, count: Int) = bytes.read(position, count).also { read += it.size }
        }
        val index = MatroskaIndexer(source, places = 10).build()!!
        assertTrue(index.size in 8..13)
        assertTrue("gelesen: $read von ${data.size}", read < data.size * 3 / 4)
    }

    @Test
    fun picksLastPointBeforeTarget() {
        val index = SeekIndex(longArrayOf(1_000, 2_000, 3_000), longArrayOf(10, 20, 30), 4_000)
        assertEquals(0, index.indexBefore(0))
        assertEquals(0, index.indexBefore(1_999))
        assertEquals(1, index.indexBefore(2_000))
        assertEquals(2, index.indexBefore(9_000))
    }

    private companion object {
        const val EBML = 0x1A45DFA3L
        const val SEGMENT = 0x18538067L
        const val SEEK_HEAD = 0x114D9B74L
        const val SEEK = 0x4DBBL
        const val SEEK_ID = 0x53ABL
        const val SEEK_POSITION = 0x53ACL
        const val INFO = 0x1549A966L
        const val TIMESTAMP_SCALE = 0x2AD7B1L
        const val CLUSTER = 0x1F43B675L
        const val TIMESTAMP = 0xE7L
        const val SIMPLE_BLOCK = 0xA3L
        const val CUES = 0x1C53BB6BL
        const val VOID = 0xECL
        const val CRC = 0xBFL
        val UNKNOWN_LENGTH = ByteArray(8) { position -> (if (position == 0) 0x01 else 0xFF).toByte() }
    }
}
