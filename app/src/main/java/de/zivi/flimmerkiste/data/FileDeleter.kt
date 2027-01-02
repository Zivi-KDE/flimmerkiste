package de.zivi.flimmerkiste.data

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import java.io.FileNotFoundException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Löscht Videodateien endgültig vom Gerät, samt der Untertitel, die nur zu ihnen gehören. */
class FileDeleter(private val resolver: ContentResolver) {

    /** Ob Android das Löschen in diesem Ordner dauerhaft erlaubt hat. */
    fun canWrite(tree: String): Boolean {
        val uri = Uri.parse(tree)
        return resolver.persistedUriPermissions.any { it.uri == uri && it.isWritePermission }
    }

    /** Liefert die Dateien, die danach wirklich nicht mehr da sind. */
    suspend fun delete(files: List<VideoFile>): List<VideoFile> = withContext(Dispatchers.IO) {
        files.filter { file ->
            val isGone = remove(Uri.parse(file.uri))
            // Erst wenn das Video weg ist, sind seine Untertitel überflüssig.
            if (isGone) file.subtitles.forEach { remove(Uri.parse(it.uri)) }
            isGone
        }
    }

    private fun remove(uri: Uri): Boolean {
        try {
            DocumentsContract.deleteDocument(resolver, uri)
        } catch (_: Exception) {
            // Entzogener Zugriff, fehlende Karte oder schon gelöscht. Was davon zutrifft, zeigt die Nachfrage.
        }
        return isMissing(uri)
    }

    /** Nur true, wenn der Anbieter die Datei sicher nicht mehr kennt. */
    private fun isMissing(uri: Uri): Boolean =
        try {
            resolver.query(uri, arrayOf(Document.COLUMN_DOCUMENT_ID), null, null, null)
                ?.use { it.count == 0 } ?: false
        } catch (_: SecurityException) {
            false
        } catch (e: Exception) {
            // Für fehlende Dateien meldet Android eine FileNotFoundException, oft in einer anderen verpackt.
            isStorageThere(uri) && generateSequence<Throwable>(e) { it.cause }.any {
                it is FileNotFoundException || it.message.orEmpty().contains("FileNotFoundException") ||
                    it.message.orEmpty().contains("Missing file")
            }
        }

    /** Ist die Karte herausgezogen, fehlt auch jede Datei. Gelöscht ist sie deshalb nicht. */
    private fun isStorageThere(uri: Uri): Boolean =
        try {
            val root = DocumentsContract.buildDocumentUriUsingTree(uri, DocumentsContract.getTreeDocumentId(uri))
            resolver.query(root, arrayOf(Document.COLUMN_DOCUMENT_ID), null, null, null)?.use { it.count > 0 } ?: false
        } catch (_: Exception) {
            false
        }
}
