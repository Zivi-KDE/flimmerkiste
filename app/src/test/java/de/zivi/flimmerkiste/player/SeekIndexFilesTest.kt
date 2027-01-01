package de.zivi.flimmerkiste.player

import java.io.File
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SeekIndexFilesTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val directory: File get() = File(folder.root, "sprungstellen")

    private fun index(durationUs: Long? = 9_000) =
        SeekIndex(longArrayOf(0, 4_000, 8_000), longArrayOf(0, 700, 1_500), durationUs)

    @Test
    fun `übersteht einen Neustart`() {
        SeekIndexFiles(directory).write("a", StoredIndex(index(), isForced = true))
        SeekIndexFiles(directory).write("b", StoredIndex(index(durationUs = null), isForced = false))

        val first = SeekIndexFiles(directory).read("a")!!
        assertTrue(first.isForced)
        assertArrayEquals(longArrayOf(0, 4_000, 8_000), first.index!!.timesUs)
        assertArrayEquals(longArrayOf(0, 700, 1_500), first.index!!.positions)
        assertEquals(9_000L, first.index!!.durationUs)

        val second = SeekIndexFiles(directory).read("b")!!
        assertFalse(second.isForced)
        assertNull(second.index!!.durationUs)
        assertNull(SeekIndexFiles(directory).read("c"))
    }

    @Test
    fun `merkt sich auch, dass ein Index nicht taugt`() {
        val files = SeekIndexFiles(directory)
        files.write("a", StoredIndex(index(), isForced = true))
        files.write("a", StoredIndex(null, isForced = true))
        val stored = files.read("a")!!
        assertNull(stored.index)
        assertTrue(stored.isForced)
    }

    @Test
    fun `der Schlüssel steht nicht im Dateinamen`() {
        SeekIndexFiles(directory).write("Geheim", StoredIndex(index(), isForced = false))
        val name = directory.list()!!.single()
        assertTrue(name, Regex("[0-9a-f]{64}").matches(name))
    }

    @Test
    fun `kaputte Dateien zählen nicht`() {
        val files = SeekIndexFiles(directory)
        files.write("a", StoredIndex(index(), isForced = true))
        val file = directory.listFiles()!!.single()
        val data = file.readBytes()
        for (length in 0 until data.size) {
            file.writeBytes(data.copyOf(length))
            assertNull(files.read("a"))
        }
        file.writeBytes(data)
        assertNotNull(files.read("a"))
    }

    @Test
    fun `die ältesten verschwinden`() {
        val files = SeekIndexFiles(directory, maxFiles = 3)
        for (number in 1..3) {
            files.write("$number", StoredIndex(index(), isForced = false))
            directory.listFiles()!!.filter { it.lastModified() > 1_000_000_000 }
                .forEach { it.setLastModified(number * 10_000_000L) }
        }
        files.write("4", StoredIndex(index(), isForced = false))
        assertEquals(3, directory.list()!!.size)
        assertNull(files.read("1"))
        assertNotNull(files.read("2"))
        assertNotNull(files.read("4"))
    }
}

class PipRulesTest {
    @Test
    fun `nur was läuft, kommt ins kleine Fenster`() {
        fun mayEnter(plays: Boolean = false, counts: Boolean = false, problem: Boolean = false, done: Boolean = false) =
            PipRules.mayEnter(plays, counts, problem, done)
        assertTrue(mayEnter(plays = true))
        assertTrue(mayEnter(counts = true))
        assertFalse(mayEnter())
        assertFalse(mayEnter(plays = true, problem = true))
        assertFalse(mayEnter(plays = true, done = true))
    }

    @Test
    fun `Seitenverhältnis samt Bildpunkten und Grenzen`() {
        assertEquals(17_778, PipRules.aspect(1920, 1080, 1f))
        // Ein altes Breitbild mit breiten Bildpunkten.
        assertEquals(17_778, PipRules.aspect(720, 576, 64f / 45f))
        assertEquals(23_900, PipRules.aspect(3000, 1000, 1f))
        assertEquals(4_185, PipRules.aspect(100, 1000, 1f))
        assertEquals(17_778, PipRules.aspect(1920, 1080, 0f))
        assertNull(PipRules.aspect(0, 0, 1f))
    }
}
