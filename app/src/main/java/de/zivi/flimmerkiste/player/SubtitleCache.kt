package de.zivi.flimmerkiste.player

import android.content.Context
import android.net.Uri
import de.zivi.flimmerkiste.data.SubtitleFile
import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Legt Untertitel als UTF-8 im Cache ab. Viele ältere .srt-Dateien sind in Windows-1252 gespeichert,
 * ohne diesen Schritt wären dort alle Umlaute kaputt.
 */
class SubtitleCache(private val context: Context) {

    data class Prepared(val source: SubtitleFile, val uri: Uri)

    suspend fun prepare(subtitles: List<SubtitleFile>): List<Prepared> = withContext(Dispatchers.IO) {
        val directory = File(context.cacheDir, "untertitel")
        directory.deleteRecursively()
        directory.mkdirs()
        subtitles.mapIndexedNotNull { index, subtitle ->
            try {
                val bytes = context.contentResolver.openInputStream(Uri.parse(subtitle.uri))?.use(::readLimited)
                    ?: return@mapIndexedNotNull null
                val target = File(directory, "$index.srt")
                target.writeText(decode(bytes), Charsets.UTF_8)
                Prepared(subtitle, Uri.fromFile(target))
            } catch (_: Exception) {
                // Ein unlesbarer Untertitel darf das Abspielen nicht verhindern.
                null
            }
        }
    }

    private fun readLimited(stream: InputStream): ByteArray? {
        val bytes = stream.readBytes()
        return bytes.takeIf { it.size <= MAX_BYTES }
    }

    private fun decode(bytes: ByteArray): String {
        val hasUtf16Mark = bytes.size >= 2 &&
            ((bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) ||
                (bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()))
        if (hasUtf16Mark) return bytes.toString(Charsets.UTF_16)
        return try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes))
                .toString()
                .removePrefix("\uFEFF")
        } catch (_: CharacterCodingException) {
            bytes.toString(Charset.forName("windows-1252"))
        }
    }

    private companion object {
        const val MAX_BYTES = 5_000_000
    }
}
