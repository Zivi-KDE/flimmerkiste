package de.zivi.flimmerkiste.skip

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/** Legt Tonabdrücke im Cache-Ordner ab. Die Namen der Dateien sind Prüfsummen. Alle Funktionen blockieren den Thread. */
class AudioPrintFiles(private val directory: File, private val maxFiles: Int = 300) {
    @Synchronized
    fun read(key: String): AudioPrint? {
        val file = fileOf(key)
        if (!file.isFile) return null
        val print = try {
            DataInputStream(file.inputStream().buffered()).use { input ->
                if (input.readInt() != VERSION) return@use null
                val isWhole = input.readBoolean()
                val count = input.readInt()
                if (count < 0 || file.length() != HEADER + count * 4L) return@use null
                AudioPrint(IntArray(count) { input.readInt() }, isWhole)
            }
        } catch (_: IOException) {
            null
        }
        if (print == null) file.delete() else file.setLastModified(System.currentTimeMillis())
        return print
    }

    @Synchronized
    fun write(key: String, print: AudioPrint) {
        val target = fileOf(key)
        val temporary = File(directory, target.name + ".neu")
        try {
            directory.mkdirs()
            DataOutputStream(temporary.outputStream().buffered()).use { output ->
                output.writeInt(VERSION)
                output.writeBoolean(print.isWhole)
                output.writeInt(print.size)
                for (value in print.values) output.writeInt(value)
            }
            if (!temporary.renameTo(target)) temporary.delete()
            val files = directory.listFiles().orEmpty()
            if (files.size > maxFiles) {
                files.map { it to it.lastModified() }.sortedBy { it.second }.take(files.size - maxFiles)
                    .forEach { (file, _) -> file.delete() }
            }
        } catch (_: IOException) {
            temporary.delete()
        }
    }

    private fun fileOf(key: String): File {
        val hash = MessageDigest.getInstance("SHA-256").digest(key.toByteArray(Charsets.UTF_8))
        return File(directory, hash.joinToString("") { "%02x".format(it) })
    }

    private companion object {
        /** Erhöhen, wenn sich die Berechnung in [AudioPrinter] ändert. Alte Abdrücke passen dann nicht mehr zu neuen. */
        const val VERSION = 1
        const val HEADER = 4 + 1 + 4
    }
}
