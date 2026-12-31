package de.zivi.flimmerkiste.data

import android.net.Uri
import de.zivi.flimmerkiste.parse.FilenameParser
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class ScanStatus(val running: Boolean = false, val found: Int = 0)

/** Hält die Liste aller Videodateien und gleicht sie mit den ausgewählten Ordnern ab. */
class LibraryRepository(
    private val store: JsonStore<Library>,
    private val settings: JsonStore<Settings>,
    private val scanner: FolderScanner,
    private val parser: FilenameParser,
    private val scope: CoroutineScope,
) {
    val library: StateFlow<Library?> = store.state

    /** null, solange die Bibliothek noch geladen wird. */
    val titles: StateFlow<List<MediaTitle>?> = store.state
        .map { library ->
            library?.let { loaded ->
                CatalogBuilder.build(loaded.files.filter { it.tree !in loaded.unavailableTrees })
            }
        }
        .flowOn(Dispatchers.Default)
        .stateIn(scope, SharingStarted.Eagerly, null)

    private val mutableScan = MutableStateFlow(ScanStatus())
    val scan: StateFlow<ScanStatus> = mutableScan.asStateFlow()

    private val scanMutex = Mutex()
    private var scanJob: Job? = null
    private var lastScanAt = 0L

    suspend fun load() {
        store.load()
    }

    /** Startet das Einlesen neu. Ein laufendes Einlesen wird abgebrochen. */
    @Synchronized
    fun rescan() {
        scanJob?.cancel()
        lastScanAt = System.currentTimeMillis()
        scanJob = scope.launch {
            scanMutex.withLock {
                mutableScan.value = ScanStatus(running = true)
                try {
                    scanAll()
                } finally {
                    mutableScan.value = ScanStatus()
                }
            }
        }
    }

    fun rescanIfStale() {
        if (System.currentTimeMillis() - lastScanAt > STALE_MS) rescan()
    }

    private suspend fun scanAll() {
        val folders = settings.load().folders
        val old = store.load()
        val oldById = old.files.associateBy { it.id }
        val files = LinkedHashMap<String, VideoFile>()
        val kept = ArrayList<VideoFile>()
        val unavailable = LinkedHashSet<String>()
        val now = System.currentTimeMillis()

        for (folder in folders) {
            val before = files.size
            val result = scanner.scan(Uri.parse(folder.uri)) { found ->
                mutableScan.value = ScanStatus(running = true, found = before + found)
            }
            if (result == null) {
                unavailable += folder.uri
                kept += old.files.filter { it.tree == folder.uri }
                continue
            }
            val isFirstScan = folder.uri !in old.scannedTrees
            for (found in result.files) {
                if (found.id in files) continue
                files[found.id] = toVideoFile(found, folder, oldById[found.id], old.parserVersion, isFirstScan, now)
            }
            kept += old.files.filter { file ->
                file.tree == folder.uri && result.failedFolders.any { file.folders.take(it.size) == it }
            }
        }
        // Dateien aus gerade nicht lesbaren Ordnern bleiben gemerkt, sofern sie nicht anderswo gefunden wurden.
        for (file in kept) files.putIfAbsent(file.id, file)

        store.update { current ->
            Library(
                parserVersion = FilenameParser.VERSION,
                files = files.values.toList(),
                unavailableTrees = unavailable,
                scannedTrees = folders.map { it.uri }.toSet().let { uris ->
                    uris.filter { it !in unavailable || it in current.scannedTrees }.toSet()
                },
            )
        }
    }

    private fun toVideoFile(
        found: FolderScanner.FoundFile,
        folder: SourceFolder,
        old: VideoFile?,
        oldParserVersion: Int,
        isFirstScan: Boolean,
        now: Long,
    ): VideoFile {
        val canReuse = old != null && oldParserVersion == FilenameParser.VERSION &&
            old.name == found.name && old.folders == found.folders
        val parsed = if (old != null && canReuse) old.parsed else parser.parse(found.name, found.folders)
        // Beim ersten Einlesen eines Ordners zählt das Datum der Datei, danach der Zeitpunkt des Fundes.
        val addedAt = old?.addedAt
            ?: if (isFirstScan && found.modified in 1L until now) found.modified else now
        return VideoFile(
            id = found.id,
            uri = found.uri,
            tree = folder.uri,
            name = found.name,
            folders = found.folders,
            size = found.size,
            modified = found.modified,
            addedAt = addedAt,
            subtitles = found.subtitles,
            parsed = parsed,
        )
    }

    private companion object {
        const val STALE_MS = 10 * 60 * 1000L
    }
}
