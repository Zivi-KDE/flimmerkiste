package de.zivi.flimmerkiste.skip

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Abdruck einer Tonspur: 32 Bits für je 0,128 Sekunden. Aus ihm lässt sich der Ton nicht zurückgewinnen.
 *
 * Jedes Bit sagt, ob sich das Verhältnis zweier benachbarter Tonhöhen gegenüber kurz davor nach oben oder unten
 * bewegt hat. Lautstärke und Tonformat spielen dadurch kaum eine Rolle. Stille hat den Wert [QUIET].
 *
 * @param isWhole ob die ganze Datei darin steckt oder nur ihr Anfang
 */
class AudioPrint(val values: IntArray, val isWhole: Boolean) {
    val size: Int get() = values.size

    companion object {
        const val RATE = 8_000
        const val WINDOW = 4_096
        const val STEP = 1_024
        const val QUIET = 0

        /** Zeit, zu der ein Wert gehört. Er beschreibt den Wechsel zwischen seinem Fenster und dem vor [LAG] Schritten. */
        fun timeMs(index: Int): Long = ((index - LAG / 2) * STEP + WINDOW / 2) * 1000L / RATE

        fun indexAt(ms: Long): Int = ((ms * RATE / 1000 - WINDOW / 2) / STEP).toInt().coerceAtLeast(0) + LAG / 2

        internal const val LAG = 2
    }
}

/** Baut einen [AudioPrint] aus fortlaufendem Ton. Nimmt jede übliche Abtastrate und Kanalzahl. */
class AudioPrinter {
    private val window = FloatArray(AudioPrint.WINDOW)
    private var filled = 0
    private var values = IntArray(4_096)
    private var count = 0
    private val history = Array(AudioPrint.LAG) { FloatArray(BITS) }
    private val current = FloatArray(BITS)
    private var frames = 0

    private val real = FloatArray(AudioPrint.WINDOW)
    private val imaginary = FloatArray(AudioPrint.WINDOW)
    private val edges = edges()

    // Umrechnen auf 8000 Hz: Alle Werte, die auf einen neuen fallen, werden gemittelt.
    private var phase = 0.0
    private var sum = 0f
    private var summed = 0
    private var held = 0f

    val size: Int get() = count

    /** @param sample liefert den gemischten Wert (-1 bis 1) an einer Stelle */
    inline fun add(length: Int, rate: Int, sample: (Int) -> Float) {
        for (index in 0 until length) push(sample(index), rate)
    }

    @PublishedApi
    internal fun push(value: Float, rate: Int) {
        sum += value
        summed++
        phase += AudioPrint.RATE.toDouble() / rate
        if (phase < 1.0) return
        held = sum / summed
        sum = 0f
        summed = 0
        while (phase >= 1.0) {
            phase -= 1.0
            put(held)
        }
    }

    /** Füllt eine Lücke im Ton, damit alle folgenden Zeiten stimmen. */
    fun addSilence(ms: Long) = repeat((ms * AudioPrint.RATE / 1000).toInt()) { put(0f) }

    fun result(isWhole: Boolean) = AudioPrint(values.copyOf(count), isWhole)

    private fun put(value: Float) {
        window[filled++] = value
        if (filled < AudioPrint.WINDOW) return
        finish()
        window.copyInto(window, 0, AudioPrint.STEP)
        filled = AudioPrint.WINDOW - AudioPrint.STEP
    }

    private fun finish() {
        for (i in window.indices) {
            real[i] = window[i] * HANN[i]
            imaginary[i] = 0f
        }
        Fourier.transform(real, imaginary)
        var total = 0.0
        var previous = 0f
        for (band in 0..BITS) {
            var energy = 0.0
            for (bin in edges[band] until edges[band + 1]) {
                energy += (real[bin] * real[bin] + imaginary[bin] * imaginary[bin]).toDouble()
            }
            energy /= edges[band + 1] - edges[band]
            total += energy
            val level = ln(energy + 1e-7).toFloat()
            if (band > 0) current[band - 1] = previous - level
            previous = level
        }
        var bits = 0
        val slot = frames % AudioPrint.LAG
        if (frames >= AudioPrint.LAG && total > QUIET_ENERGY) {
            for (bit in 0 until BITS) if (current[bit] > history[slot][bit]) bits = bits or (1 shl bit)
            // Kommt praktisch nie vor, darf aber nicht als Stille gelten.
            if (bits == AudioPrint.QUIET) bits = 1
        }
        current.copyInto(history[slot])
        frames++
        if (count == values.size) values = values.copyOf(count * 2)
        values[count++] = bits
    }

    private companion object {
        const val BITS = 32
        const val LOWEST = 250.0
        const val HIGHEST = 3_000.0

        /** Summe über alle Bänder. Darunter ist nur noch Rauschen. */
        const val QUIET_ENERGY = 0.02

        val HANN = FloatArray(AudioPrint.WINDOW) {
            (0.5 - 0.5 * cos(2 * PI * it / (AudioPrint.WINDOW - 1))).toFloat()
        }

        /** Grenzen der 33 Bänder, nach Gehör verteilt. */
        fun edges(): IntArray = IntArray(BITS + 2) {
            val hertz = LOWEST * exp(ln(HIGHEST / LOWEST) * it / (BITS + 1))
            (hertz * AudioPrint.WINDOW / AudioPrint.RATE).roundToInt()
        }
    }
}

/** Schnelle Fourier-Transformation für [AudioPrint.WINDOW] Werte. */
internal object Fourier {
    private const val SIZE = AudioPrint.WINDOW
    private val cosines = FloatArray(SIZE / 2) { cos(2 * PI * it / SIZE).toFloat() }
    private val sines = FloatArray(SIZE / 2) { sin(2 * PI * it / SIZE).toFloat() }

    fun transform(real: FloatArray, imaginary: FloatArray) {
        var j = 0
        for (i in 1 until SIZE) {
            var bit = SIZE shr 1
            while (j and bit != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j xor bit
            if (i < j) {
                real[i] = real[j].also { real[j] = real[i] }
                imaginary[i] = imaginary[j].also { imaginary[j] = imaginary[i] }
            }
        }
        var length = 2
        while (length <= SIZE) {
            val half = length / 2
            val step = SIZE / length
            for (start in 0 until SIZE step length) {
                for (k in 0 until half) {
                    val c = cosines[k * step]
                    val s = sines[k * step]
                    val low = start + k
                    val high = low + half
                    val r = real[high] * c + imaginary[high] * s
                    val i = imaginary[high] * c - real[high] * s
                    real[high] = real[low] - r
                    imaginary[high] = imaginary[low] - i
                    real[low] += r
                    imaginary[low] += i
                }
            }
            length *= 2
        }
    }
}
