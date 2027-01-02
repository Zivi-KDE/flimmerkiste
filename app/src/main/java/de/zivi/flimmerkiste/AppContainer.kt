package de.zivi.flimmerkiste

import android.content.Context
import android.content.Intent
import android.net.Uri
import coil3.SingletonImageLoader
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.size.Size
import de.zivi.flimmerkiste.data.FileDeleter
import de.zivi.flimmerkiste.data.FolderScanner
import de.zivi.flimmerkiste.data.FrameStore
import de.zivi.flimmerkiste.data.HomeBuilder
import de.zivi.flimmerkiste.data.HomeState
import de.zivi.flimmerkiste.data.JsonStore
import de.zivi.flimmerkiste.data.Library
import de.zivi.flimmerkiste.data.LibraryRepository
import de.zivi.flimmerkiste.data.Metadata
import de.zivi.flimmerkiste.data.MetadataRepository
import de.zivi.flimmerkiste.data.MetadataStatus
import de.zivi.flimmerkiste.data.Progress
import de.zivi.flimmerkiste.data.ProgressRepository
import de.zivi.flimmerkiste.data.Settings
import de.zivi.flimmerkiste.data.SourceFolder
import de.zivi.flimmerkiste.data.TitleView
import de.zivi.flimmerkiste.data.TmdbClient
import de.zivi.flimmerkiste.data.VideoFile
import de.zivi.flimmerkiste.parse.FilenameParser
import de.zivi.flimmerkiste.player.SeekIndexCache
import de.zivi.flimmerkiste.skip.SkipKind
import de.zivi.flimmerkiste.skip.SkipMark
import de.zivi.flimmerkiste.skip.SkipPlan
import de.zivi.flimmerkiste.skip.SkipRepository
import de.zivi.flimmerkiste.skip.SoundTrace
import de.zivi.flimmerkiste.skip.StoredSkips
import java.io.File
import java.time.LocalDate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer

/** Baut alle Bausteine der App zusammen und hält sie, solange der Prozess lebt. */
class AppContainer(private val context: Context) {
    /** Läuft weiter, wenn ein Bildschirm geschlossen wird. So geht kein Speichervorgang verloren. */
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val directory = File(context.filesDir, "daten")
    private val settingsStore = JsonStore(File(directory, "einstellungen.json"), Settings.serializer(), Settings())

    val settings: StateFlow<Settings?> = settingsStore.state

    val progress = ProgressRepository(
        JsonStore(
            File(directory, "fortschritt.json"),
            MapSerializer(String.serializer(), Progress.serializer()),
            emptyMap(),
        ),
    )

    private val tmdb = TmdbClient { settingsStore.load().tmdbKey }

    val metadata = MetadataRepository(
        JsonStore(
            File(directory, "beschreibungen.json"),
            MapSerializer(String.serializer(), Metadata.serializer()),
            emptyMap(),
        ),
        tmdb,
        ::saveImage,
    )

    private val scanner = FolderScanner(context.contentResolver)

    private val deleter = FileDeleter(context.contentResolver)

    /** Standbilder aus den Videos selbst, wenn es bei TMDB keines gibt. */
    val frames = FrameStore(context)

    /** Sprungstellen für Dateien, die selbst keine brauchbaren enthalten. */
    val seekIndexes = SeekIndexCache(context.contentResolver, File(context.cacheDir, "sprungstellen"))

    /** Intro, Rückblick und Abspann. */
    val skips = SkipRepository(
        context,
        JsonStore(
            File(directory, "ueberspringen.json"),
            MapSerializer(String.serializer(), MapSerializer(SkipKind.serializer(), SkipMark.serializer())),
            emptyMap(),
        ),
        results = JsonStore(
            File(directory, "gefundene_stellen.json"),
            MapSerializer(String.serializer(), StoredSkips.serializer()),
            emptyMap(),
        ),
        traces = JsonStore(
            File(directory, "tonspuren.json"),
            MapSerializer(String.serializer(), ListSerializer(SoundTrace.serializer())),
            emptyMap(),
        ),
    )

    val library = LibraryRepository(
        store = JsonStore(File(directory, "bibliothek.json"), Library.serializer(), Library()),
        settings = settingsStore,
        scanner = scanner,
        parser = FilenameParser(),
        scope = scope,
    )

    val views: StateFlow<List<TitleView>?> =
        combine(library.titles, metadata.entries) { titles, entries ->
            if (titles == null || entries == null) null else titles.map { TitleView(it, entries[it.id]) }
        }.flowOn(Dispatchers.Default).stateIn(scope, SharingStarted.Eagerly, null)

    val home: StateFlow<HomeState?> =
        combine(views, progress.entries) { titles, entries ->
            if (titles == null || entries == null) {
                null
            } else {
                HomeBuilder.build(titles, entries, LocalDate.now().toEpochDay())
            }
        }.flowOn(Dispatchers.Default).stateIn(scope, SharingStarted.Eagerly, null)

    private val metadataTrigger = MutableStateFlow(0)

    /** Ob die App gerade zu sehen ist. */
    private val isForeground = MutableStateFlow(false)

    init {
        scope.launch {
            settingsStore.load()
            progress.load()
            skips.load()
            metadata.load()
            library.load()
        }
        scope.launch {
            skips.load()
            prepareSkips()
        }
        scope.launch {
            combine(library.titles, metadataTrigger) { titles, trigger -> titles to trigger }
                .distinctUntilChanged()
                .collectLatest { (titles, _) -> metadata.refresh(titles.orEmpty()) }
        }
    }

    /** Untersucht angefangene Serien schon beim Öffnen der App, damit die Knöpfe ab der ersten Sekunde da sind. */
    private suspend fun prepareSkips() {
        combine(library.titles, isForeground, skips.searching, settings) { titles, isVisible, searching, current ->
            titles.takeIf { isVisible && searching == 0 && current?.skipButtons == true }
        }.distinctUntilChanged().collectLatest { titles ->
            if (titles == null) return@collectLatest
            // Erst soll die Oberfläche in Ruhe aufgebaut werden.
            delay(PREPARE_DELAY_MS)
            skips.prepare(SkipPlan.beforeWatching(titles, progress.load(), PREPARED_SERIES))
        }
    }

    /** Alle Serien, am Ladegerät. Liefert true, wenn nichts mehr offen ist. */
    suspend fun prepareAllSkips(): Boolean {
        if (!settingsStore.load().skipButtons) return true
        val titles = library.titles.filterNotNull().first()
        return skips.prepare(SkipPlan.everything(titles, progress.load()))
    }

    fun onForeground() {
        isForeground.value = true
        library.onForeground()
        // War TMDB beim letzten Mal nicht erreichbar, klappt es jetzt vielleicht.
        if (metadata.status.value is MetadataStatus.Failed) metadataTrigger.value += 1
    }

    fun onBackground() {
        isForeground.value = false
        library.onBackground()
    }

    /** Merkt sich einen Ordner dauerhaft. Liefert false, wenn der Zugriff nicht erhalten bleibt. */
    suspend fun addFolder(uri: Uri): Boolean {
        // Mit Schreibrecht klappt später auch das Löschen. Manche Anbieter erlauben nur das Lesen.
        if (!keepAccess(uri, READ_WRITE) && !keepAccess(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)) return false
        val name = scanner.folderName(uri) ?: uri.lastPathSegment?.substringAfterLast('/') ?: uri.toString()
        settingsStore.update { current ->
            if (current.folders.any { it.uri == uri.toString() }) {
                current
            } else {
                current.copy(folders = current.folders + SourceFolder(uri.toString(), name))
            }
        }
        library.rescan()
        return true
    }

    private fun keepAccess(uri: Uri, flags: Int): Boolean =
        try {
            context.contentResolver.takePersistableUriPermission(uri, flags)
            true
        } catch (_: SecurityException) {
            false
        }

    fun canDeleteIn(tree: String): Boolean = deleter.canWrite(tree)

    /** Merkt sich die Erlaubnis zum Löschen für einen Ordner, der vorher nur gelesen werden durfte. */
    fun allowDeleting(tree: Uri): Boolean = keepAccess(tree, READ_WRITE)

    fun folderLabel(tree: String): String =
        settings.value?.folders?.firstOrNull { it.uri == tree }?.name ?: Uri.parse(tree).lastPathSegment.orEmpty()

    /**
     * Löscht Dateien endgültig und liefert die, die wirklich weg sind. Der Fortschritt bleibt gespeichert, damit
     * gelöschte Folgen weiter als gesehen gelten und es bei der nächsten weitergeht.
     */
    suspend fun deleteFiles(files: List<VideoFile>): List<VideoFile> = withContext(Dispatchers.Default + NonCancellable) {
        val gone = deleter.delete(files)
        if (gone.isNotEmpty()) {
            val ids = gone.mapTo(HashSet()) { it.id }
            progress.beforeDeleting(library.titles.value.orEmpty().filter { title -> title.files.any { it.id in ids } }, ids)
            library.forget(gone)
            gone.forEach { frames.forget(it) }
        }
        gone
    }

    suspend fun removeFolder(folder: SourceFolder) {
        settingsStore.update { current -> current.copy(folders = current.folders.filter { it.uri != folder.uri }) }
        try {
            context.contentResolver.releasePersistableUriPermission(
                Uri.parse(folder.uri),
                if (canDeleteIn(folder.uri)) READ_WRITE else Intent.FLAG_GRANT_READ_URI_PERMISSION,
            )
        } catch (_: SecurityException) {
            // Der Zugriff war schon entzogen.
        }
        library.rescan()
    }

    suspend fun finishWelcome() {
        settingsStore.update { it.copy(welcomeDone = true) }
    }

    suspend fun setAutoplayNext(enabled: Boolean) {
        settingsStore.update { it.copy(autoplayNext = enabled) }
    }

    suspend fun setPipOnLeave(enabled: Boolean) {
        settingsStore.update { it.copy(pipOnLeave = enabled) }
    }

    suspend fun setSkipButtons(enabled: Boolean) {
        settingsStore.update { it.copy(skipButtons = enabled) }
    }

    suspend fun setSkipAlone(enabled: Boolean) {
        settingsStore.update { it.copy(skipAlone = enabled) }
    }

    suspend fun setPauseOnRecording(enabled: Boolean) {
        settingsStore.update { it.copy(pauseOnRecording = enabled) }
    }

    /** Prüft und speichert den Schlüssel. Wirft TmdbException, wenn TMDB ihn ablehnt oder nicht erreichbar ist. */
    suspend fun saveTmdbKey(key: String) {
        val trimmed = key.trim()
        if (trimmed.isNotEmpty()) tmdb.checkKey(trimmed)
        settingsStore.update { it.copy(tmdbKey = trimmed) }
        if (trimmed.isNotEmpty()) {
            retryMetadata()
        } else {
            // Ein neuer Durchlauf räumt auch eine alte Fehlermeldung zum entfernten Schlüssel weg.
            metadataTrigger.value += 1
        }
    }

    /** Sucht noch einmal nach allem, was bisher keinen Treffer hat. */
    suspend fun retryMetadata() {
        metadata.forgetMisses()
        metadataTrigger.value += 1
    }

    private suspend fun saveImage(url: String) {
        // Die Originaldatei landet im Bildspeicher. Entpackt wird sie hier nur winzig, um Speicher zu sparen.
        val request = ImageRequest.Builder(context)
            .data(url)
            .size(Size(32, 32))
            .memoryCachePolicy(CachePolicy.DISABLED)
            .build()
        SingletonImageLoader.get(context).execute(request)
    }

    private companion object {
        const val PREPARE_DELAY_MS = 3_000L
        const val PREPARED_SERIES = 6
        const val READ_WRITE = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
    }
}
