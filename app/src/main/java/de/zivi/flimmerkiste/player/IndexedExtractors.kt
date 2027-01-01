package de.zivi.flimmerkiste.player

import android.net.Uri
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.SeekPoint
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.mkv.MatroskaExtractor

/**
 * Liefert die üblichen Extraktoren von Media3. Nur der für MKV und WebM bekommt die Sprungstellen aus [index],
 * falls er selbst keine findet.
 */
class IndexedExtractorsFactory(private val index: SeekIndex) : ExtractorsFactory {
    // Mit eigenem Index gibt es keine brauchbaren Cues. Ein Verweis ins Leere soll nicht stören.
    private val extractors = DefaultExtractorsFactory()
        .setMatroskaExtractorFlags(MatroskaExtractor.FLAG_DISABLE_SEEK_FOR_CUES)

    override fun createExtractors(): Array<Extractor> = wrap(extractors.createExtractors())

    override fun createExtractors(uri: Uri, responseHeaders: Map<String, List<String>>): Array<Extractor> =
        wrap(extractors.createExtractors(uri, responseHeaders))

    private fun wrap(originals: Array<out Extractor>): Array<Extractor> =
        Array(originals.size) { position ->
            val original = originals[position]
            if (original.getUnderlyingImplementation() is MatroskaExtractor) {
                IndexedExtractor(original, index)
            } else {
                original
            }
        }
}

/** Reicht alles an [original] weiter und tauscht nur eine nicht springbare SeekMap aus. */
private class IndexedExtractor(private val original: Extractor, private val index: SeekIndex) : Extractor {
    override fun sniff(input: ExtractorInput): Boolean = original.sniff(input)

    override fun init(output: ExtractorOutput) = original.init(IndexedOutput(output, index))

    override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int = original.read(input, seekPosition)

    override fun seek(position: Long, timeUs: Long) = original.seek(position, timeUs)

    override fun release() = original.release()

    override fun getUnderlyingImplementation(): Extractor = original.getUnderlyingImplementation()
}

private class IndexedOutput(private val output: ExtractorOutput, private val index: SeekIndex) : ExtractorOutput {
    override fun track(id: Int, type: Int): TrackOutput = output.track(id, type)

    override fun endTracks() = output.endTracks()

    override fun seekMap(seekMap: SeekMap) {
        output.seekMap(if (seekMap.isSeekable()) seekMap else IndexedSeekMap(index, seekMap.getDurationUs()))
    }
}

private class IndexedSeekMap(private val index: SeekIndex, statedDurationUs: Long) : SeekMap {
    // Fehlt die Dauer in der Datei, ist die Angabe negativ oder 0. Dann zählt die geschätzte.
    private val duration =
        if (statedDurationUs >= index.timesUs.last() && statedDurationUs > 0) statedDurationUs else index.durationUs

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
