package de.zivi.flimmerkiste.data

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import de.zivi.flimmerkiste.parse.FilenameParser
import java.util.Locale
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Durchsucht einen ausgewählten Ordner direkt über DocumentsContract, eine Abfrage je Unterordner. */
class FolderScanner(private val resolver: ContentResolver) {

    data class FoundFile(
        val id: String,
        val uri: String,
        val name: String,
        val folders: List<String>,
        val size: Long,
        val modified: Long,
        val subtitles: List<SubtitleFile>,
    )

    data class Result(
        val files: List<FoundFile>,
        /** Unterordner, die sich nicht lesen ließen. Ihre bekannten Dateien bleiben erhalten. */
        val failedFolders: List<List<String>>,
        /** Ob Dateien übergangen wurden, die gerade noch geladen werden. */
        val hasUnfinished: Boolean,
    )

    private data class Folder(val documentId: String, val path: List<String>)

    private data class Child(
        val documentId: String,
        val name: String,
        val mimeType: String,
        val size: Long,
        val modified: Long,
        /** Nachweislich leer. Manche Anbieter nennen gar keine Größe, das zählt nicht. */
        val isEmpty: Boolean,
    )

    /** Name des ausgewählten Ordners oder null, wenn er nicht erreichbar ist. */
    suspend fun folderName(tree: Uri): String? = withContext(Dispatchers.IO) {
        try {
            val root = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
            resolver.query(root, arrayOf(Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Fremde Dokumentanbieter werfen hier sehr unterschiedliche Fehler.
            null
        }
    }

    /** Liefert null, wenn der Ordner selbst nicht erreichbar ist. */
    suspend fun scan(tree: Uri, onFound: (Int) -> Unit): Result? = withContext(Dispatchers.IO) {
        val rootName = folderName(tree) ?: return@withContext null
        val rootId = DocumentsContract.getTreeDocumentId(tree)
        val files = ArrayList<FoundFile>()
        val failed = ArrayList<List<String>>()
        var hasUnfinished = false
        val visited = hashSetOf(rootId)
        val pending = ArrayDeque<Folder>()
        pending.addLast(Folder(rootId, listOf(rootName)))

        while (pending.isNotEmpty()) {
            ensureActive()
            val folder = pending.removeAt(pending.lastIndex)
            val children = listChildren(tree, folder.documentId)
            if (children == null) {
                if (folder.documentId == rootId) return@withContext null
                failed.add(folder.path)
                continue
            }
            for (child in children) {
                val isFolder = child.mimeType == Document.MIME_TYPE_DIR
                if (isFolder && !child.name.startsWith(".") && visited.add(child.documentId)) {
                    pending.addLast(Folder(child.documentId, folder.path + child.name))
                }
            }
            files += videosIn(tree, folder, children)
            if (!hasUnfinished) hasUnfinished = hasUnfinished(children)
            onFound(files.size)
        }
        Result(files, failed, hasUnfinished)
    }

    private fun hasUnfinished(children: List<Child>): Boolean {
        val now = System.currentTimeMillis()
        val names = children.mapTo(HashSet()) { it.name.lowercase(Locale.ROOT) }
        return children.any { child ->
            child.mimeType != Document.MIME_TYPE_DIR && CopyCheck.isStillGrowing(child.modified, now) &&
                (CopyCheck.isPartialVideo(child.name, FilenameParser.VIDEO_EXTENSIONS) ||
                    (isVideo(child) && (child.isEmpty || CopyCheck.hasPartialName(child.name, names))))
        }
    }

    private fun videosIn(tree: Uri, folder: Folder, children: List<Child>): List<FoundFile> {
        val names = children.mapTo(HashSet()) { it.name.lowercase(Locale.ROOT) }
        // Leere Dateien und solche mit vorläufigem Namen werden gerade erst geladen.
        val videos = children.filter { isVideo(it) && !it.isEmpty && !CopyCheck.hasPartialName(it.name, names) }
        if (videos.isEmpty()) return emptyList()
        val subtitles = children.filter { it.mimeType != Document.MIME_TYPE_DIR && extension(it.name) == "srt" }
        val assigned = SubtitleMatcher.assign(videos.map { it.name }, subtitles.map { it.name })
        return videos.map { video ->
            FoundFile(
                id = "${tree.authority}|${video.documentId}",
                uri = documentUri(tree, video),
                name = video.name,
                folders = folder.path,
                size = video.size,
                modified = video.modified,
                subtitles = subtitles.filter { assigned[it.name] == video.name }.map { subtitle ->
                    val info = SubtitleMatcher.describe(video.name, subtitle.name)
                    SubtitleFile(documentUri(tree, subtitle), subtitle.name, info.language, info.forced)
                },
            )
        }
    }

    private fun documentUri(tree: Uri, child: Child): String =
        DocumentsContract.buildDocumentUriUsingTree(tree, child.documentId).toString()

    private fun isVideo(child: Child): Boolean {
        if (child.mimeType == Document.MIME_TYPE_DIR || child.name.startsWith(".")) return false
        val extension = extension(child.name)
        if (extension !in FilenameParser.VIDEO_EXTENSIONS) return false
        // Winzige .ts-Dateien sind Programmtexte, keine Videos.
        if (extension == "ts" && child.size in 1L until MIN_TS_SIZE) return false
        val base = child.name.substringBeforeLast('.').lowercase(Locale.ROOT)
        return !(SAMPLE.containsMatchIn(base) && child.size in 0L until MAX_SAMPLE_SIZE)
    }

    private fun listChildren(tree: Uri, documentId: String): List<Child>? {
        return try {
            val uri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, documentId)
            resolver.query(uri, PROJECTION, null, null, null)?.use { cursor ->
                val result = ArrayList<Child>(cursor.count)
                while (cursor.moveToNext()) {
                    val id = cursor.getString(0) ?: continue
                    val name = cursor.getString(1) ?: continue
                    result += Child(
                        documentId = id,
                        name = name,
                        mimeType = cursor.getString(2).orEmpty(),
                        size = if (cursor.isNull(3)) 0 else cursor.getLong(3),
                        modified = if (cursor.isNull(4)) 0 else cursor.getLong(4),
                        isEmpty = !cursor.isNull(3) && cursor.getLong(3) == 0L,
                    )
                }
                result
            }
        } catch (_: Exception) {
            // Entzogener Zugriff, entfernte Karte oder Fehler im Dokumentanbieter.
            null
        }
    }

    private fun extension(name: String): String = name.substringAfterLast('.', "").lowercase(Locale.ROOT)

    private companion object {
        const val MIN_TS_SIZE = 1_000_000L
        const val MAX_SAMPLE_SIZE = 150_000_000L
        val SAMPLE = Regex("""(?:^|[ ._\-])sample$""")
        val PROJECTION = arrayOf(
            Document.COLUMN_DOCUMENT_ID,
            Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_MIME_TYPE,
            Document.COLUMN_SIZE,
            Document.COLUMN_LAST_MODIFIED,
        )
    }
}
