package de.zivi.flimmerkiste.player

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.SeekPoint
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.flv.FlvExtractor
import androidx.media3.extractor.mkv.MatroskaExtractor
import androidx.media3.extractor.mp4.FragmentedMp4Extractor
import androidx.media3.extractor.ts.TsExtractor

/**
 * So weit sucht Media3 in TS-Dateien an Anfang und Ende nach Zeitmarken. Die Vorgabe von gut 100 KB reicht bei
 * hoher Datenrate, Füllpaketen oder Resten am Ende nicht.
 */
private const val TS_SEARCH_BYTES = 11_000 * 188

/** Die üblichen Extraktoren von Media3, so eingestellt wie überall in der App. */
fun defaultExtractors(): DefaultExtractorsFactory =
    DefaultExtractorsFactory().setTsExtractorTimestampSearchBytes(TS_SEARCH_BYTES)

/**
 * Liefert die üblichen Extraktoren von Media3. Die für MKV, WebM, MPEG-TS, FLV und MP4 in Stücken bekommen
 * die Sprungstellen aus [index].
 */
class IndexedExtractorsFactory(private val index: SeekIndex) : ExtractorsFactory {
    // Mit eigenem Index gibt es keine brauchbaren Cues. Ein Verweis ins Leere soll nicht stören.
    private val extractors = defaultExtractors()
        .setMatroskaExtractorFlags(MatroskaExtractor.FLAG_DISABLE_SEEK_FOR_CUES)

    override fun createExtractors(): Array<Extractor> = wrap(extractors.createExtractors())

    override fun createExtractors(uri: Uri, responseHeaders: Map<String, List<String>>): Array<Extractor> =
        wrap(extractors.createExtractors(uri, responseHeaders))

    private fun wrap(originals: Array<out Extractor>): Array<Extractor> =
        Array(originals.size) { position ->
            val original = originals[position]
            when (original.getUnderlyingImplementation()) {
                is MatroskaExtractor, is TsExtractor, is FlvExtractor -> IndexedExtractor(original, ::replaceUnseekable)
                // Die Tabelle vor einem Stück kennt nur dieses Stück. Sie ist springbar, aber viel zu kurz.
                // Deshalb zählt hier keine der gemeldeten Angaben, auch keine spätere.
                is FragmentedMp4Extractor -> IndexedExtractor(original) { mp4SeekMap }
                else -> original
            }
        }

    private val mp4SeekMap = IndexedSeekMap(index, index.durationUs ?: C.TIME_UNSET)

    /** Ersetzt nur eine nicht springbare SeekMap. */
    private fun replaceUnseekable(original: SeekMap): SeekMap {
        if (original.isSeekable()) return original
        // Fehlt die Dauer in der Datei, ist die Angabe negativ oder 0. Dann zählt die geschätzte.
        val stated = original.getDurationUs()
        val isUsable = stated >= index.timesUs.last() && stated > 0
        return IndexedSeekMap(index, if (isUsable) stated else index.durationUs ?: C.TIME_UNSET)
    }
}

/**
 * Reicht alles an [original] weiter und tauscht nur die gemeldeten SeekMaps aus. Will der Extraktor beim Lesen
 * selbst an eine andere Stelle, geht auch das unverändert durch.
 */
private class IndexedExtractor(
    private val original: Extractor,
    private val replace: (SeekMap) -> SeekMap,
) : Extractor {
    override fun sniff(input: ExtractorInput): Boolean = original.sniff(input)

    override fun init(output: ExtractorOutput) = original.init(IndexedOutput(output, replace))

    override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int = original.read(input, seekPosition)

    override fun seek(position: Long, timeUs: Long) = original.seek(position, timeUs)

    override fun release() = original.release()

    override fun getUnderlyingImplementation(): Extractor = original.getUnderlyingImplementation()
}

private class IndexedOutput(
    private val output: ExtractorOutput,
    private val replace: (SeekMap) -> SeekMap,
) : ExtractorOutput {
    override fun track(id: Int, type: Int): TrackOutput = output.track(id, type)

    override fun endTracks() = output.endTracks()

    override fun seekMap(seekMap: SeekMap) = output.seekMap(replace(seekMap))
}

private class IndexedSeekMap(private val index: SeekIndex, private val duration: Long) : SeekMap {
    override fun isSeekable(): Boolean = true

    override fun getDurationUs(): Long = duration

    override fun getSeekPoints(timeUs: Long): SeekMap.SeekPoints {
        val before = index.indexBefore(timeUs)
        val first = pointAt(before)
        return if (first.timeUs >= timeUs || before == index.size - 1) {
            SeekMap.SeekPoints(first)
        } else {
            SeekMap.SeekPoints(first, pointAt(before + 1))
        }
    }

    private fun pointAt(position: Int) = SeekPoint(index.timesUs[position], index.positions[position])
}
