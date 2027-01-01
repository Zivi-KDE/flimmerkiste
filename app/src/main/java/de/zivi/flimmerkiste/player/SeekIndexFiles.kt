package de.zivi.flimmerkiste.player

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/** [index] ist null, wenn sich die Datei mit eigenen Sprungstellen nicht abspielen ließ. */
class StoredIndex(val index: SeekIndex?, val isForced: Boolean)

/**
 * Legt Sprungstellen im Cache-Ordner ab. Die Namen der Dateien dort sind Prüfsummen und verraten nichts über
 * die Videos. Alle Funktionen blockieren den Thread.
 */
class SeekIndexFiles(private val directory: File, private val maxFiles: Int = MAX_FILES) {

    /** Liefert null, wenn nichts Brauchbares gespeichert ist. */
    @Synchronized
    fun read(key: String): StoredIndex? {
        val file = fileOf(key)
        if (!file.isFile) return null
        val stored = try {
            DataInputStream(file.inputStream().buffered()).use { decode(it, file.length()) }
        } catch (_: IOException) {
            null
        }
        // Der Zeitpunkt zeigt beim Aufräumen, was zuletzt gebraucht wurde.
        if (stored == null) file.delete() else file.setLastModified(System.currentTimeMillis())
        return stored
    }

    @Synchronized
    fun write(key: String, stored: StoredIndex) {
        val target = fileOf(key)
        val temporary = File(directory, target.name + ".neu")
        try {
            directory.mkdirs()
            DataOutputStream(temporary.outputStream().buffered()).use { encode(it, stored) }
            if (!temporary.renameTo(target)) temporary.delete()
            removeOldest()
        } catch (_: IOException) {
            // Ohne Speicherplatz wird beim nächsten Mal eben neu gesucht.
            temporary.delete()
        }
    }

    private fun encode(output: DataOutputStream, stored: StoredIndex) {
        val index = stored.index
        output.writeInt(VERSION)
        output.writeBoolean(stored.isForced)
        output.writeLong(index?.durationUs ?: UNKNOWN)
        output.writeInt(index?.size ?: 0)
        if (index == null) return
        for (time in index.timesUs) output.writeLong(time)
        for (position in index.positions) output.writeLong(position)
    }

    private fun decode(input: DataInputStream, length: Long): StoredIndex? {
        if (input.readInt() != VERSION) return null
        val isForced = input.readBoolean()
        val duration = input.readLong()
        val count = input.readInt()
        if (count < 0 || length != HEADER + count * 16L) return null
        if (count == 0) return StoredIndex(null, isForced)
        val times = LongArray(count) { input.readLong() }
        val positions = LongArray(count) { input.readLong() }
        for (point in 0 until count) {
            if (positions[point] < 0 || (point > 0 && times[point] <= times[point - 1])) return null
        }
        return StoredIndex(SeekIndex(times, positions, duration.takeIf { it != UNKNOWN }), isForced)
    }

    private fun removeOldest() {
        val files = directory.listFiles().orEmpty()
        if (files.size <= maxFiles) return
        files.map { it to it.lastModified() }.sortedBy { it.second }.take(files.size - maxFiles)
            .forEach { (file, _) -> file.delete() }
    }

    private fun fileOf(key: String): File {
        val hash = MessageDigest.getInstance("SHA-256").digest(key.toByteArray(Charsets.UTF_8))
        return File(directory, hash.joinToString("") { "%02x".format(it) })
    }

    private companion object {
        /** Erhöhen, wenn sich der Aufbau ändert oder die Suche besser wird. Ältere Dateien zählen dann nicht mehr. */
        const val VERSION = 1
        const val MAX_FILES = 200
        const val UNKNOWN = -1L

        /** Version, Merkmal, Dauer und Anzahl. */
        const val HEADER = 4 + 1 + 8 + 4
    }
}
