package de.zivi.flimmerkiste.skip

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Künstliche Folgen: Jeder Abschnitt ist eine Melodie aus Zufallstönen, fest über seine Nummer. */
class SkipFinderTest {
    private val rate = 16_000
    private val finder = SkipFinder()

    private fun sound(seed: Int, seconds: Double): FloatArray {
        val random = Random(seed)
        val result = FloatArray((seconds * rate).toInt())
        var start = 0
        while (start < result.size) {
            val length = random.nextInt(rate / 8, rate / 2)
            val tones = List(4) { random.nextDouble(200.0, 3_000.0) to random.nextDouble(0.03, 0.15) }
            for (i in start until minOf(start + length, result.size)) {
                var value = random.nextDouble(-0.005, 0.005)
                for ((hertz, level) in tones) value += level * sin(2 * PI * hertz * (i - start) / rate)
                result[i] = value.toFloat()
            }
            start += length
        }
        return result
    }

    private fun print(vararg parts: FloatArray, level: Float = 1f, isWhole: Boolean = true): AudioPrint {
        val printer = AudioPrinter()
        for (part in parts) printer.add(part.size, rate) { part[it] * level }
        return printer.result(isWhole)
    }

    private fun FloatArray.cut(from: Double, to: Double) = copyOfRange((from * rate).toInt(), (to * rate).toInt())

    private fun near(expectedSeconds: Double, actualMs: Long, toleranceMs: Long = 1_000) =
        assertTrue("$actualMs statt ${expectedSeconds * 1000}", abs(expectedSeconds * 1000 - actualMs) <= toleranceMs)

    private val intro = sound(1, 30.0)
    private val end = sound(2, 40.0)
    private val first = sound(3, 240.0)
    private val second = sound(4, 240.0)

    @Test
    fun `findet Intro an verschiedenen Stellen und bei anderer Lautstärke`() {
        val a = print(sound(10, 20.3), intro, first)
        val b = print(sound(11, 47.9), intro, second, level = 0.3f)
        val inA = finder.intro(a, b)!!
        near(20.3, inA.startMs)
        near(50.3, inA.endMs)
        val inB = finder.intro(b, a)!!
        near(47.9, inB.startMs)
        near(77.9, inB.endMs)
    }

    @Test
    fun `meldet kein Intro bei fremden Folgen und bei derselben Datei`() {
        assertNull(finder.intro(print(first), print(second)))
        assertNull(finder.intro(print(first), print(first)))
    }

    @Test
    fun `Stille ist keine Gemeinsamkeit`() {
        val silence = FloatArray(40 * rate)
        assertNull(finder.intro(print(silence, first), print(silence, second)))
    }

    @Test
    fun `findet Abspann und erkennt ob danach noch etwas kommt`() {
        val a = print(first, end)
        val b = print(second, end, sound(12, 25.0))
        val inA = finder.credits(a, b)!!
        near(240.0, inA.startMs)
        assertTrue(SkipRules.merge(emptyMap(), emptyList(), listOf(inA), 280_000).single().reachesEnd)
        val inB = finder.credits(b, a)!!
        near(240.0, inB.startMs)
        near(280.0, inB.endMs)
        assertEquals(false, SkipRules.merge(emptyMap(), emptyList(), listOf(inB), 305_000).single().reachesEnd)
    }

    @Test
    fun `kurze Folge verwechselt Abspann und Intro nicht`() {
        val a = print(sound(60, 10.0), intro, sound(61, 100.0), end)
        val b = print(sound(62, 5.0), intro, sound(63, 100.0), end)
        near(10.0, finder.intro(a, b)!!.startMs)
        near(140.0, finder.credits(a, b)!!.startMs)
        assertNull(finder.intro(print(sound(61, 100.0), end), print(sound(63, 100.0), end)))
    }

    @Test
    fun `Abspann braucht ganze Folgen`() {
        assertNull(finder.credits(print(first, end, isWhole = false), print(second, end)))
    }

    @Test
    fun `findet Rückblick aus Schnipseln der vorigen Folgen bis zum Intro`() {
        val before = print(intro, first)
        val clips = arrayOf(
            sound(20, 2.0), first.cut(100.0, 105.5), second.cut(31.0, 37.2), first.cut(20.0, 25.0), first.cut(180.0, 188.0),
        )
        val length = clips.sumOf { it.size } / rate.toDouble()
        val episode = print(*clips, intro, sound(21, 200.0))
        val found = finder.intro(episode, before)
        val recap = finder.recap(episode, listOf(before, print(second)), found)!!
        assertEquals(0, recap.startMs)
        near(length, recap.endMs)
        near(length, found!!.startMs)
    }

    @Test
    fun `findet Rückblick auch wenn nur kurze Stellen aus vielen Szenen passen`() {
        // Zwischen den Schnipseln redet jemand darüber, dort passt nichts.
        val parts = listOf(20.0, 62.0, 110.0, 171.0, 205.0).flatMapIndexed { i, at ->
            listOf(first.cut(at, at + 4.2), sound(60 + i, 9.0))
        }
        val a = print(*parts.toTypedArray(), intro, second)
        val b = print(sound(21, 11.0), intro, first)
        val found = finder.recap(a, listOf(b), finder.intro(a, b))!!
        assertEquals(0L, found.startMs)
        assertTrue("${found.endMs}", found.endMs in 54_000L..67_000L)
    }

    @Test
    fun `einzelne wiederkehrende Klänge in neuen Szenen sind kein Rückblick`() {
        // Zwei kurze Stellen in zwei Minuten neuer Handlung, etwa dieselbe Erkennungsmelodie.
        val a = print(sound(70, 30.0), first.cut(20.0, 24.5), sound(71, 28.0), first.cut(90.0, 94.5), sound(72, 40.0), intro, second)
        val b = print(sound(21, 11.0), intro, first)
        assertNull(finder.recap(a, listOf(b), finder.intro(a, b)))
    }

    @Test
    fun `Intro allein und einzelne kurze Wiederholung sind kein Rückblick`() {
        val before = print(intro, first)
        val episode = print(sound(30, 15.0), intro, sound(31, 200.0))
        assertNull(finder.recap(episode, listOf(before), finder.intro(episode, before)))
        val same = print(sound(32, 10.0), first.cut(50.0, 57.0), sound(33, 200.0))
        assertNull(finder.recap(same, listOf(before), null))
    }

    @Test
    fun `findet ein von Hand festgelegtes kurzes Intro wieder`() {
        val short = sound(40, 7.0)
        val marked = print(sound(41, 12.0), short, first)
        val other = print(sound(42, 33.3), short, second)
        assertNull(finder.intro(other, marked))
        val found = finder.locate(other, marked, SkipSegment(SkipKind.INTRO, 12_000, 19_000, SkipSource.HAND))!!
        near(33.3, found.startMs, 400)
        near(40.3, found.endMs, 400)
        assertNull(finder.locate(print(second), marked, SkipSegment(SkipKind.INTRO, 12_000, 19_000, SkipSource.HAND)))
    }

    @Test
    fun `findet das zweite Intro einer Doppelfolge`() {
        val double = print(intro, first, intro, second)
        val found = finder.intro(double, print(sound(50, 9.0), intro, sound(51, 100.0)))!!
        val both = listOf(found, finder.secondIntro(double, found)!!).sortedBy { it.startMs }
        near(0.0, both[0].startMs)
        near(270.0, both[1].startMs)
        near(300.0, both[1].endMs)
        assertNull(finder.secondIntro(print(intro, first), found))
    }

    @Test
    fun `bricht auf Wunsch ab`() {
        assertNull(SkipFinder { true }.intro(print(intro, first), print(intro, second)))
    }

    @Test
    fun `Abtastrate ändert den Abdruck kaum`() {
        val double = FloatArray(intro.size * 3) { intro[it / 3] }
        val printer = AudioPrinter()
        printer.add(double.size, rate * 3) { double[it] }
        val a = printer.result(true)
        val b = print(intro)
        assertEquals(b.size.toDouble(), a.size.toDouble(), 1.0)
        val wrong = (0 until minOf(a.size, b.size)).sumOf { Integer.bitCount(a.values[it] xor b.values[it]) }
        assertTrue("$wrong", wrong < a.size * 6)
    }

    @Test
    fun `ein leerer Abdruck stört nicht`() {
        val empty = AudioPrint(IntArray(0), true)
        assertNull(finder.intro(empty, print(first)))
        assertNull(finder.credits(empty, empty))
        assertNull(finder.recap(empty, listOf(empty), null))
        assertNotNull(AudioPrinter().result(true))
    }
}
