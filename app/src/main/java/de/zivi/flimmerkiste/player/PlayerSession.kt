package de.zivi.flimmerkiste.player

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackGroup
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import de.zivi.flimmerkiste.AppContainer
import de.zivi.flimmerkiste.R
import de.zivi.flimmerkiste.data.Episode
import de.zivi.flimmerkiste.data.TitleKind
import de.zivi.flimmerkiste.data.TitleView
import de.zivi.flimmerkiste.data.VideoFile
import de.zivi.flimmerkiste.data.VideoProbe
import de.zivi.flimmerkiste.data.WatchLogic
import de.zivi.flimmerkiste.skip.FoundSkips
import de.zivi.flimmerkiste.skip.SkipKind
import de.zivi.flimmerkiste.skip.SkipMark
import de.zivi.flimmerkiste.skip.SkipRules
import de.zivi.flimmerkiste.skip.SkipSegment
import de.zivi.flimmerkiste.ui.appVersion
import de.zivi.flimmerkiste.ui.episodeCode
import de.zivi.flimmerkiste.ui.formatTime
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Verständliche Meldung statt eines schwarzen Bildes. */
data class PlayerProblem(val title: String, val text: String, val canContinue: Boolean = false)

data class TrackOption(
    val label: String,
    val selected: Boolean,
    val supported: Boolean,
    val group: TrackGroup,
    val index: Int,
    val language: String?,
    /** Erzwungene Untertitel aus einer `.srt` neben dem Video. */
    val isForcedFile: Boolean,
)

/**
 * Steuert den ExoPlayer und stellt seinen Zustand für die Oberfläche bereit.
 * Alle Aufrufe kommen aus dem Hauptthread.
 *
 * Beim Sperren und Verlassen gibt [onStop] den Player frei. Datei, Stelle, Pause oder Wiedergabe, Spurwahl und
 * "ohne Ton" merkt sich die Session, damit [onStart] genau dort weitermacht.
 */
class PlayerSession(
    private val context: Context,
    private val container: AppContainer,
    private val scope: CoroutineScope,
    val titleId: String,
    private var fileId: String,
    private var startOver: Boolean,
) {
    var player by mutableStateOf<ExoPlayer?>(null)
        private set
    var heading by mutableStateOf("")
        private set
    var subheading by mutableStateOf("")
        private set
    var isPlaying by mutableStateOf(false)
        private set
    var isBuffering by mutableStateOf(true)
        private set
    var positionMs by mutableLongStateOf(0L)
        private set
    var durationMs by mutableLongStateOf(0L)
        private set
    var problem by mutableStateOf<PlayerProblem?>(null)
        private set
    var next by mutableStateOf<Episode?>(null)
        private set

    /** Verbleibende Sekunden bis zur nächsten Folge, null wenn kein Countdown läuft. */
    var countdown by mutableStateOf<Int?>(null)
        private set
    var audioTracks by mutableStateOf<List<TrackOption>>(emptyList())
        private set
    var textTracks by mutableStateOf<List<TrackOption>>(emptyList())
        private set

    /** Alles gesehen, der Bildschirm kann sich schließen. */
    var isFinished by mutableStateOf(false)
        private set

    /** Kurzer Hinweis als Text aus den Ressourcen. Verschwindet von selbst. */
    var notice by mutableStateOf<Int?>(null)
        private set

    /** Alle bekannten Stellen zum Überspringen in der offenen Datei. */
    var skips by mutableStateOf<List<SkipSegment>>(emptyList())
        private set

    /** Die Stelle, für die gerade ein Knopf erscheinen soll. */
    var skipNow by mutableStateOf<SkipSegment?>(null)
        private set

    /** Von Hand gesetzte Marken der offenen Datei. */
    var skipMarks by mutableStateOf<Map<SkipKind, SkipMark>>(emptyMap())
        private set

    val currentFileId: String get() = fileId

    /** Ob die Wiedergabe läuft oder von selbst beginnt, sobald genug geladen ist. */
    var willPlay by mutableStateOf(false)
        private set
    private var videoSize by mutableStateOf(VideoSize.UNKNOWN)

    private val subtitleCache = SubtitleCache(context)
    private var view: TitleView? = null
    private var current: VideoFile? = null
    private var isOpened = false
    private var wasReady = false

    /** Ob die nächste Datei gleich spielt. Gilt nur, bis sie an den Player übergeben ist. */
    private var playWhenOpened = true

    /** Ob der Player die Datei schon hat. Vorher werden noch Untertitel und Sprungstellen vorbereitet. */
    private var isHandedOver = false

    /** Einmal "Ohne Ton ansehen" gilt, bis der Player geschlossen wird. */
    private var ignoreMissingAudio = false

    /** Stand beim Öffnen. Ohne Springen darf ihn keine frühere Stelle ersetzen. 0 nach "Von vorn". */
    private var savedPositionMs = 0L

    private class ResumePoint(val fileId: String, val positionMs: Long)

    /** Stelle beim letzten [onStop]. Gilt, bis die Datei wieder bereit ist. */
    private var resumePoint: ResumePoint? = null

    /** Stelle, an der die Datei gerade geöffnet wird. null, sobald sie bereit ist. */
    private var openingAtMs: Long? = null

    /** Spurwahl beim letzten [onStop], denn der nächste Player beginnt sonst mit den Vorgaben. */
    private var trackParameters: TrackSelectionParameters? = null
    private var tickJob: Job? = null
    private var loadJob: Job? = null
    private var countdownJob: Job? = null
    private var durationJob: Job? = null
    private var noticeJob: Job? = null

    /** Eigene Sprungstellen der offenen Datei, falls der Player ohne sie nicht auskommt. */
    private var found: FoundIndex? = null
    private var subtitles: List<MediaItem.SubtitleConfiguration> = emptyList()

    /** Je geöffneter Datei gibt es höchstens eine Suche. */
    private var hasSearched = false
    private var isSearching = false
    private var searchJob: Job? = null

    /** Sprünge, um die jemand während der Suche gebeten hat. */
    private val pendingSeek = PendingSeek()

    /** Von Hand gewählte Spuren als Platz in der Liste. Nach dem Neuöffnen werden sie wieder gewählt. */
    private var chosenAudio: Int? = null
    private var chosenText: Int? = null
    private var restoresTracks = false

    /** Ob die App die laufenden Untertitel nach [ForcedTextRules] selbst gewählt hat. */
    private var hasPickedText = false

    /** Woher [durationMs] kommt, wenn der Player keine Dauer kennt. */
    private var durationSource: Int? = null
    private var fileFacts: FileFacts? = null
    private var factsJob: Job? = null

    private var foundSkips = FoundSkips()
    private var skipJob: Job? = null

    /** Davon ist die App schon einmal selbst weggesprungen. Wer zurückspult, will es sehen. */
    private val skippedAlone = HashSet<SkipKind>()

    private val recordingPause = RecordingPause()
    private val microphone = MicrophoneWatcher(context) { isInUse -> onMicrophone(isInUse) }

    fun onStart() {
        if (player != null) return
        val exoPlayer = ExoPlayer.Builder(
            context,
            DefaultRenderersFactory(context).setEnableDecoderFallback(true),
        ).build()
        exoPlayer.setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                .build(),
            true,
        )
        exoPlayer.setHandleAudioBecomingNoisy(true)
        exoPlayer.trackSelectionParameters = trackParameters
            ?: exoPlayer.trackSelectionParameters.buildUpon().setPreferredAudioLanguage("de").build()
        exoPlayer.addListener(listener)
        player = exoPlayer
        willPlay = playWhenOpened
        recordingPause.onDecision()
        microphone.start()

        tickJob = scope.launch {
            var ticks = 0
            while (isActive) {
                delay(TICK_MS)
                updatePosition()
                ticks++
                if (ticks % TICKS_PER_SAVE == 0 && isPlaying) save()
            }
        }
        loadJob = scope.launch {
            val loaded = container.views.filterNotNull().first().firstOrNull { it.id == titleId }
            val file = loaded?.title?.files?.firstOrNull { it.id == fileId }
            if (loaded == null || file == null) {
                showProblem(R.string.problem_missing_title, R.string.problem_missing_text)
                return@launch
            }
            view = loaded
            open(file)
        }
    }

    /** @param staysPaused ob die Wiedergabe beim Zurückkehren angehalten bleibt, auch wenn sie gerade lief */
    fun onStop(staysPaused: Boolean = false) {
        val exoPlayer = player ?: return
        save()
        val upcoming = next
        if (countdown != null && upcoming != null) {
            // Beim Zurückkehren geht es mit der nächsten Folge weiter, aber erst auf Knopfdruck.
            fileId = upcoming.file.id
            playWhenOpened = false
            resumePoint = null
        } else {
            // Vor der Übergabe weiß der Player noch nicht, ob er spielen soll. Dann gilt weiter die alte Absicht.
            if (isHandedOver) {
                playWhenOpened = exoPlayer.playWhenReady && exoPlayer.playbackState != Player.STATE_ENDED
            }
            if (staysPaused) playWhenOpened = false
            val position = if (isOpened) {
                WatchLogic.positionToRemember(
                    canSeek = exoPlayer.isCurrentMediaItemSeekable,
                    savedMs = savedPositionMs,
                    positionMs = exoPlayer.currentPosition,
                )
            } else {
                openingAtMs
            }
            // Ohne neue Stelle bleibt die vorige stehen, etwa wenn zweimal kurz hintereinander gesperrt wird.
            if (position != null) resumePoint = ResumePoint(fileId, position)
        }
        trackParameters = exoPlayer.trackSelectionParameters
        isHandedOver = false
        openingAtMs = null
        willPlay = false
        cancelCountdown()
        tickJob?.cancel()
        loadJob?.cancel()
        durationJob?.cancel()
        factsJob?.cancel()
        microphone.stop()
        skipJob?.cancel()
        skipNow = null
        cancelSearch()
        hideNotice()
        isOpened = false
        isPlaying = false
        player = null
        exoPlayer.removeListener(listener)
        exoPlayer.release()
    }

    private suspend fun open(file: VideoFile) {
        cancelCountdown()
        durationJob?.cancel()
        factsJob?.cancel()
        cancelSearch()
        hideNotice()
        hasSearched = false
        found = null
        // Nach dem Entsperren ist es dieselbe Datei. Dann gilt die Auswahl von Hand weiter.
        val isSameFile = current?.id == file.id
        skipJob?.cancel()
        skipNow = null
        if (!isSameFile) {
            foundSkips = FoundSkips()
            skips = emptyList()
            skipMarks = emptyMap()
            skippedAlone.clear()
            chosenAudio = null
            chosenText = null
            hasPickedText = false
        }
        restoresTracks = isSameFile
        durationSource = null
        fileFacts = null
        isHandedOver = false
        openingAtMs = null
        isOpened = false
        wasReady = false
        isBuffering = true
        willPlay = playWhenOpened
        problem = null
        audioTracks = emptyList()
        textTracks = emptyList()
        current = file
        fileId = file.id
        updateHeadings(file)

        val saved = container.progress.load()[file.progressKey]
        val remembered = resumePoint?.takeIf { it.fileId == file.id }?.positionMs
        savedPositionMs = WatchLogic.positionToOpen(remembered, startOver, saved?.positionMs)
        openingAtMs = savedPositionMs
        val start = (savedPositionMs - RESUME_REWIND_MS).coerceAtLeast(0L)
        positionMs = start
        durationMs = saved?.durationMs ?: 0L

        subtitles = subtitleCache.prepare(file.subtitles).mapIndexed { index, prepared ->
            MediaItem.SubtitleConfiguration.Builder(prepared.uri)
                .setId("$SUBTITLE_FILE_ID$index")
                .setMimeType(MimeTypes.APPLICATION_SUBRIP)
                .setLanguage(prepared.source.language)
                .setLabel(subtitleLabel(prepared.source.language, prepared.source.forced, prepared.source.name))
                // Damit zeigt der Player Untertitel für fremdsprachige Stellen von selbst.
                .setSelectionFlags(if (prepared.source.forced) C.SELECTION_FLAG_FORCED else 0)
                .build()
        }
        // Nur Dateien ohne brauchbares Verzeichnis bekommen eigene Sprungstellen. Alles andere läuft wie gewohnt.
        found = container.seekIndexes.get(file)
        val exoPlayer = player ?: return
        // Eine Auswahl von Hand gilt nur für die eine Datei. Die bevorzugte Sprache bleibt bestehen.
        if (!isSameFile) {
            exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters.buildUpon()
                .clearOverrides()
                .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false)
                .build()
        }
        exoPlayer.setMediaSource(mediaSource(file), start)
        exoPlayer.playWhenReady = playWhenOpened
        isHandedOver = true
        playWhenOpened = true
        exoPlayer.prepare()
        findSkips(file)
    }

    private fun mediaSource(file: VideoFile): MediaSource {
        val mediaItem = MediaItem.Builder()
            .setUri(Uri.parse(file.uri))
            .setSubtitleConfigurations(subtitles)
            .build()
        val own = found
        val factory = if (own == null) {
            DefaultMediaSourceFactory(context, defaultExtractors())
        } else {
            DefaultMediaSourceFactory(context, IndexedExtractorsFactory(own.index))
        }
        return factory.createMediaSource(mediaItem)
    }

    // Nachträglich springbar machen

    /** Der Player hält die Datei für nicht springbar. Dann baut die App die Sprungstellen selbst. */
    private fun searchIndex(file: VideoFile) {
        hasSearched = true
        isSearching = true
        if (savedPositionMs > 0) showNotice(R.string.player_searching, stays = true)
        searchJob = scope.launch {
            val result = container.seekIndexes.force(file)
            isSearching = false
            if (result != null) {
                found = result
                reopen(file)
                return@launch
            }
            if (savedPositionMs > 0 || !pendingSeek.isEmpty) showNotice(R.string.player_no_seeking)
            pendingSeek.clear()
        }
    }

    private fun cancelSearch() {
        searchJob?.cancel()
        isSearching = false
        pendingSeek.clear()
        if (notice == R.string.player_searching) hideNotice()
    }

    /** Öffnet die laufende Datei neu, damit [found] gilt. Ob sie spielt oder steht, bleibt dabei gleich. */
    private fun reopen(file: VideoFile) {
        val exoPlayer = player ?: return
        save()
        val position = exoPlayer.currentPosition.coerceAtLeast(0L)
        val base = WatchLogic.positionAfterReopening(savedPositionMs, position, RESUME_REWIND_MS)
        val knownDuration = found?.index?.durationUs?.let { it / 1000 } ?: durationMs.takeIf { it > 0 }
        val start = pendingSeek.resolve(base, knownDuration)
        pendingSeek.clear()
        hideNotice()
        // Bleibt die Datei wider Erwarten nicht springbar, darf der Neustart von vorn nichts überschreiben.
        savedPositionMs = maxOf(savedPositionMs, position)
        openingAtMs = start
        isOpened = false
        wasReady = false
        restoresTracks = true
        exoPlayer.stop()
        exoPlayer.setMediaSource(mediaSource(file), start)
        exoPlayer.prepare()
        isBuffering = true
        positionMs = start
    }

    private fun updateHeadings(file: VideoFile) {
        val loaded = view ?: return
        heading = loaded.name
        next = null
        subheading = ""
        if (loaded.kind == TitleKind.SERIES) {
            next = WatchLogic.nextEpisode(loaded.title, file)
            loaded.title.episodes.firstOrNull { it.file.id == file.id }?.let { subheading = describe(it) }
        }
    }

    /** Zum Beispiel "S1 F2 · Das Tor". */
    fun describe(episode: Episode): String {
        val title = view?.episodeInfo(episode)?.title ?: episode.title
        val code = episodeCode(context.resources, episode)
        return if (title == null) code else "$code · $title"
    }

    // Bedienung

    fun pipState() = PipState(
        skipLabel = skipNow?.let(::skipLabel),
        mayEnter = PipRules.mayEnter(willPlay, countdown != null, problem != null, isFinished),
        showsPause = willPlay,
        aspect = PipRules.aspect(videoSize.width, videoSize.height, videoSize.pixelWidthHeightRatio),
    )

    /** Der mittlere Knopf im kleinen Fenster. Während des Countdowns startet er gleich die nächste Folge. */
    fun toggleFromPip() {
        if (countdown != null) playNext() else togglePlay()
    }

    /** Spielt die offene Datei weiter. Liefert false, wenn es hier nichts fortzusetzen gibt. */
    fun resume(): Boolean {
        val exoPlayer = player ?: return false
        if (problem != null || countdown != null || exoPlayer.playbackState == Player.STATE_ENDED) return false
        recordingPause.onDecision()
        if (isHandedOver) {
            exoPlayer.play()
        } else {
            playWhenOpened = true
            willPlay = true
        }
        return true
    }

    fun togglePlay() {
        val exoPlayer = player ?: return
        recordingPause.onDecision()
        cancelCountdown()
        if (!isHandedOver) {
            // Die Datei wird noch vorbereitet. Die Entscheidung gilt, sobald der Player sie bekommt.
            playWhenOpened = !playWhenOpened
            willPlay = playWhenOpened
        } else if (exoPlayer.playbackState == Player.STATE_ENDED) {
            // Ganz gesehen und neu gestartet: Ab hier zählt nur noch der neue Durchlauf.
            savedPositionMs = 0L
            exoPlayer.seekTo(0)
            exoPlayer.play()
        } else if (exoPlayer.playWhenReady) {
            exoPlayer.pause()
        } else {
            exoPlayer.play()
        }
    }

    fun seekBy(offsetMs: Long) {
        val exoPlayer = player ?: return
        if (isSearching) {
            pendingSeek.add(offsetMs)
            showNotice(R.string.player_searching, stays = true)
            return
        }
        seekTo(exoPlayer.currentPosition + offsetMs)
    }

    fun seekTo(targetMs: Long) {
        val exoPlayer = player ?: return
        cancelCountdown()
        if (isSearching) {
            pendingSeek.set(targetMs)
            showNotice(R.string.player_searching, stays = true)
            return
        }
        if (isOpened && !exoPlayer.isCurrentMediaItemSeekable) {
            // Der Player würde sonst an den Anfang zurückfallen.
            showNotice(R.string.player_no_seeking)
            return
        }
        val upper = playerDuration(exoPlayer) ?: durationMs.takeIf { it > 0 } ?: Long.MAX_VALUE
        val target = targetMs.coerceIn(0L, upper)
        exoPlayer.seekTo(target)
        if (isHandedOver && openingAtMs != null) openingAtMs = target
        updatePosition()
    }

    /** @param stays lässt den Hinweis stehen, bis ihn etwas anderes ablöst */
    private fun showNotice(text: Int, stays: Boolean = false) {
        noticeJob?.cancel()
        notice = text
        if (stays) return
        noticeJob = scope.launch {
            delay(NOTICE_MS)
            notice = null
        }
    }

    private fun hideNotice() {
        noticeJob?.cancel()
        notice = null
    }

    fun playNext() {
        val upcoming = next ?: return
        save()
        cancelCountdown()
        cancelSearch()
        // Ganz anhalten: So kann die alte Datei keine Position mehr melden, während die neue vorbereitet wird.
        player?.stop()
        isOpened = false
        isHandedOver = false
        openingAtMs = null
        resumePoint = null
        startOver = false
        fileId = upcoming.file.id
        playWhenOpened = true
        willPlay = true
        loadJob?.cancel()
        loadJob = scope.launch { open(upcoming.file) }
    }

    fun cancelCountdown() {
        countdownJob?.cancel()
        countdownJob = null
        countdown = null
    }

    fun continueDespiteProblem() {
        ignoreMissingAudio = true
        problem = null
        player?.play()
    }

    fun selectAudio(option: TrackOption) {
        chosenAudio = audioTracks.indexOf(option)
        select(option, C.TRACK_TYPE_AUDIO)
    }

    /** null schaltet die Untertitel aus. */
    fun selectText(option: TrackOption?) {
        chosenText = option?.let { textTracks.indexOf(it) }
        hasPickedText = false
        if (option != null) {
            select(option, C.TRACK_TYPE_TEXT)
            return
        }
        val exoPlayer = player ?: return
        exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters.buildUpon()
            .clearOverridesOfType(C.TRACK_TYPE_TEXT)
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
            .build()
    }

    /** Nach dem Neuöffnen gelten die Spuren als neue. Die Auswahl von Hand wird deshalb wiederholt. */
    private fun restoreTracks() {
        restoresTracks = false
        val audio = chosenAudio?.let { audioTracks.getOrNull(it) }
        val text = chosenText?.let { textTracks.getOrNull(it) }
        if (audio != null && !audio.selected) select(audio, C.TRACK_TYPE_AUDIO)
        if (text != null && !text.selected) select(text, C.TRACK_TYPE_TEXT)
    }

    /**
     * Wählt erzwungene Untertitel, wenn die Tonspur keine Sprache nennt. Die bevorzugte Sprache bleibt dabei
     * unverändert, sonst liefen bei der nächsten Folge ganz normale Untertitel mit.
     */
    private fun pickForcedText() {
        val exoPlayer = player ?: return
        val audio = audioTracks.firstOrNull { it.selected } ?: return
        val parameters = exoPlayer.trackSelectionParameters
        if (hasPickedText && !ForcedTextRules.isUnnamed(audio.language)) {
            // Jemand hat zu einer Tonspur mit Sprache gewechselt. Dann entscheidet wieder der Player.
            hasPickedText = false
            exoPlayer.trackSelectionParameters = parameters.buildUpon().clearOverridesOfType(C.TRACK_TYPE_TEXT).build()
            return
        }
        val index = ForcedTextRules.pick(
            audioLanguage = audio.language,
            texts = textTracks.map { ForcedTextRules.Text(it.language, it.isForcedFile, it.supported, it.selected) },
            // "Aus" schaltet die ganze Art ab. Das übersteht auch das Sperren.
            isDecidedByHand = chosenText != null || C.TRACK_TYPE_TEXT in parameters.disabledTrackTypes,
        ) ?: return
        val option = textTracks[index]
        hasPickedText = true
        exoPlayer.trackSelectionParameters = parameters.buildUpon()
            .setOverrideForType(TrackSelectionOverride(option.group, option.index))
            .build()
    }

    private fun select(option: TrackOption, type: Int) {
        val exoPlayer = player ?: return
        val builder = exoPlayer.trackSelectionParameters.buildUpon()
            .setOverrideForType(TrackSelectionOverride(option.group, option.index))
            .setTrackTypeDisabled(type, false)
        if (option.language != null) {
            if (type == C.TRACK_TYPE_AUDIO) {
                builder.setPreferredAudioLanguage(option.language)
            } else {
                builder.setPreferredTextLanguage(option.language)
            }
        }
        exoPlayer.trackSelectionParameters = builder.build()
    }

    // Überspringen

    private fun findSkips(file: VideoFile) {
        val title = view?.title ?: return
        skipJob?.cancel()
        skipJob = scope.launch {
            launch {
                container.skips.marks.filterNotNull().collect { all ->
                    skipMarks = all[file.progressKey].orEmpty()
                    mergeSkips()
                }
            }
            val isWanted = container.settings.filterNotNull().first().skipButtons
            container.skips.find(title, file, searchesSound = isWanted).collect { found ->
                foundSkips = found
                mergeSkips()
            }
        }
    }

    private fun mergeSkips() {
        skips = SkipRules.merge(skipMarks, foundSkips.chapters, foundSkips.sound, durationMs)
        updateSkip()
    }

    private fun updateSkip() {
        val exoPlayer = player
        val settings = container.settings.value
        if (exoPlayer == null || !isOpened || settings?.skipButtons != true) {
            skipNow = null
            return
        }
        val canSeek = exoPlayer.isCurrentMediaItemSeekable
        val segment = SkipRules.active(skips, positionMs)?.takeIf { SkipRules.isUseful(it, canSeek, next != null) }
        if (segment != null && settings.skipAlone && SkipRules.skipsAlone(segment) && skippedAlone.add(segment.kind)) {
            skipNow = null
            seekTo(segment.endMs)
            showNotice(if (segment.kind == SkipKind.INTRO) R.string.skipped_intro else R.string.skipped_recap)
            return
        }
        skipNow = segment
    }

    /** Springt hinter die laufende Stelle. Nach dem Abspann beginnt gleich die nächste Folge. */
    fun skip() {
        val segment = skipNow ?: return
        val file = current ?: return
        skipNow = null
        if (!segment.reachesEnd) {
            seekTo(segment.endMs)
            return
        }
        // Wer im Abspann weitergeht, hat die Folge gesehen, auch wenn noch ein paar Minuten fehlen.
        isOpened = false
        container.scope.launch { container.progress.setWatched(listOf(file), true) }
        playNext()
    }

    fun skipLabel(segment: SkipSegment): Int = when (segment.kind) {
        SkipKind.INTRO -> R.string.skip_intro
        SkipKind.RECAP -> R.string.skip_recap
        SkipKind.PREVIEW -> R.string.skip_preview
        SkipKind.CREDITS -> if (segment.reachesEnd) R.string.player_next else R.string.skip_credits
    }

    /** Legt Anfang oder Ende an der laufenden Stelle fest. */
    fun markSkip(kind: SkipKind, isStart: Boolean) {
        setMark(kind, SkipRules.mark(kind, skipMarks[kind], positionMs, isStart, durationMs))
    }

    /** Hier gibt es nichts zu überspringen, auch wenn die App etwas gefunden hat. */
    fun removeSkip(kind: SkipKind) = setMark(kind, SkipMark(off = true))

    /** Vergisst die eigenen Angaben. Dann gilt wieder, was die App findet. */
    fun resetSkip(kind: SkipKind) = setMark(kind, null)

    private fun setMark(kind: SkipKind, mark: SkipMark?) {
        val file = current ?: return
        container.scope.launch { container.skips.setMark(file, kind, mark) }
    }

    // Mikrofon

    private fun onMicrophone(isInUse: Boolean) {
        val exoPlayer = player ?: return
        if (!isInUse) {
            if (recordingPause.onEnded() && problem == null) {
                if (isHandedOver) exoPlayer.play() else playWhenOpened = true
                willPlay = true
                hideNotice()
            }
            return
        }
        if (container.settings.value?.pauseOnRecording == false) return
        // Auch der Countdown zur nächsten Folge wartet, sonst liefe mitten in der Aufnahme eine neue Folge los.
        val isCounting = countdown != null
        cancelCountdown()
        if (isCounting || !recordingPause.onStarted(willPlay)) return
        if (isHandedOver) exoPlayer.pause() else playWhenOpened = false
        willPlay = false
        showNotice(R.string.player_paused_for_microphone)
    }

    // Zustand

    private fun updatePosition() {
        val exoPlayer = player ?: return
        if (!isOpened) return
        positionMs = exoPlayer.currentPosition.coerceAtLeast(0L)
        val duration = playerDuration(exoPlayer)
        if (duration != null && duration != durationMs) {
            durationMs = duration
            mergeSkips()
        } else {
            updateSkip()
        }
    }

    /** null, solange der Player keine brauchbare Dauer kennt. */
    private fun playerDuration(exoPlayer: ExoPlayer): Long? =
        exoPlayer.duration.takeIf { it != C.TIME_UNSET && it > 0 }

    /** Läuft nach jedem Öffnen und Neuöffnen einmal, sobald das erste Bild bereitsteht. */
    private fun onFirstReady() {
        val exoPlayer = player ?: return
        val file = current ?: return
        if (!exoPlayer.isCurrentMediaItemSeekable) {
            if (found == null && !hasSearched) {
                searchIndex(file)
            } else if (savedPositionMs > 0) {
                showNotice(R.string.player_no_seeking)
            }
        }
        // Mit eigenen Sprungstellen ist die Dauer meist schon dabei.
        if (playerDuration(exoPlayer) != null || durationSource != null || durationJob?.isActive == true) return
        durationJob = scope.launch {
            val uri = Uri.parse(file.uri)
            // Bei MP4 in Stücken nennt Android keine brauchbare Dauer. Deshalb zählt zuerst die eigene Rechnung.
            // Für alle anderen Dateien liefert sie schnell null.
            val calculated = context.contentResolver.fragmentedMp4DurationMs(uri)
            val measured = calculated ?: VideoProbe.durationMs(context, uri) ?: return@launch
            val running = player ?: return@launch
            durationSource = if (calculated != null) R.string.tech_from_boxes else R.string.tech_from_android
            if (playerDuration(running) == null) durationMs = measured
        }
    }

    private fun save() {
        val exoPlayer = player ?: return
        val file = current ?: return
        if (!isOpened) return
        val position = exoPlayer.currentPosition
        if (WatchLogic.keepsSavedPosition(exoPlayer.isCurrentMediaItemSeekable, savedPositionMs, position)) return
        // Kennt der Player keine Dauer, zählt die aus der Datei gelesene oder zuletzt gespeicherte.
        val duration = playerDuration(exoPlayer) ?: durationMs
        val at = System.currentTimeMillis()
        container.scope.launch { container.progress.report(file, position, duration, at) }
    }

    private fun onEnded() {
        val file = current ?: return
        cancelSearch()
        if (!isOpened) return
        container.scope.launch { container.progress.setWatched(listOf(file), true) }
        // Danach darf ein verspätetes Speichern den Eintrag nicht mehr ändern.
        isOpened = false
        willPlay = false
        if (durationMs > 0) positionMs = durationMs
        if (next == null) {
            isFinished = true
            return
        }
        if (container.settings.value?.autoplayNext == false) return
        countdownJob?.cancel()
        // Sofort, damit das kleine Fenster auch in diesem Augenblick noch erscheinen darf.
        countdown = COUNTDOWN_SECONDS
        countdownJob = scope.launch {
            for (second in COUNTDOWN_SECONDS downTo 1) {
                countdown = second
                delay(1000)
            }
            playNext()
        }
    }

    private val listener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            this@PlayerSession.isPlaying = isPlaying
            if (isPlaying) {
                willPlay = true
            } else if (player?.playbackState != Player.STATE_BUFFERING) {
                // Beim Springen lädt der Player. Wer den Regler nur kurz ans Ende zieht, hat den Film nicht gesehen.
                save()
            }
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            willPlay = playWhenReady
        }

        override fun onVideoSizeChanged(videoSize: VideoSize) {
            // Beim Wechsel der Datei meldet der Player kurz eine leere Größe.
            if (videoSize.width > 0) this@PlayerSession.videoSize = videoSize
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            isBuffering = playbackState == Player.STATE_BUFFERING
            when (playbackState) {
                Player.STATE_READY -> {
                    isOpened = true
                    // Erst jetzt ist die Stelle erreicht. Wer vorher sperrt, soll sie nicht verlieren.
                    startOver = false
                    resumePoint = null
                    openingAtMs = null
                    updatePosition()
                    if (!wasReady) {
                        wasReady = true
                        onFirstReady()
                    }
                }
                Player.STATE_ENDED -> onEnded()
                else -> Unit
            }
        }

        override fun onTracksChanged(tracks: Tracks) {
            audioTracks = options(tracks, C.TRACK_TYPE_AUDIO)
            textTracks = options(tracks, C.TRACK_TYPE_TEXT)
            if (restoresTracks && !tracks.isEmpty) restoreTracks()
            pickForcedText()
            checkFormats(tracks)
        }

        override fun onPlayerError(error: PlaybackException) {
            val file = current
            if (file != null && found?.isForced == true && isParsingError(error)) {
                // Der erzwungene Index passt nicht zur Datei. Ohne ihn lief sie, nur eben ohne Springen.
                container.scope.launch { container.seekIndexes.reject(file) }
                found = null
                hasSearched = true
                reopen(file)
                return
            }
            cancelSearch()
            isBuffering = false
            reportError(error)
        }
    }

    // Technische Angaben

    /** Liest Format und Aufbau der Datei, falls das noch nicht geschehen ist. */
    fun loadFacts() {
        val file = current ?: return
        if (fileFacts != null || factsJob?.isActive == true) return
        factsJob = scope.launch { fileFacts = context.contentResolver.fileFacts(Uri.parse(file.uri)) }
    }

    /**
     * Angaben für die Fehlersuche, eine je Zeile. Name, Pfad und Titel kommen darin nicht vor, auch keine
     * Bezeichnungen von Spuren: Sie stammen aus der Datei und können den Titel enthalten.
     */
    fun technicalLines(): List<String> {
        val facts = fileFacts
        val pending = context.getString(R.string.tech_pending)
        return buildList {
            add(technicalLine(R.string.tech_version, appVersion(context)))
            add(technicalLine(R.string.tech_format, facts?.let { context.getString(kindName(it.kind)) } ?: pending))
            add(technicalLine(R.string.tech_head, facts?.head ?: pending))
            add(technicalLine(R.string.tech_size, facts?.let { sizeText(it.size) } ?: pending))
            add(technicalLine(R.string.tech_duration, durationText()))
            add(technicalLine(R.string.tech_seeking, seekingText(facts)))
            add(technicalLine(R.string.tech_video, videoText()))
            add(technicalLine(R.string.tech_audio, audioText()))
            facts?.boxes?.let { boxes ->
                val text = if (boxes.isComplete) R.string.tech_box_counts else R.string.tech_box_counts_partial
                add(technicalLine(R.string.tech_boxes, context.getString(text, boxes.moof, boxes.sidx, boxes.mfra)))
            }
        }
    }

    private fun technicalLine(label: Int, value: String): String =
        context.getString(R.string.tech_line, context.getString(label), value)

    private fun sizeText(bytes: Long): String =
        context.getString(R.string.tech_bytes, String.format(Locale.GERMAN, "%.2f", bytes / 1e9), bytes)

    private fun durationText(): String {
        val fromPlayer = player?.takeIf { isOpened }?.let { playerDuration(it) }
        val shown = fromPlayer ?: durationMs
        if (shown <= 0) return context.getString(R.string.tech_unknown)
        val fromIndex = found?.index?.durationUs
        val source = when {
            fromPlayer != null && fromIndex != null && fromIndex / 1000 == fromPlayer -> R.string.tech_from_index
            fromPlayer != null -> R.string.tech_from_player
            else -> durationSource ?: R.string.tech_from_progress
        }
        return context.getString(R.string.tech_value_source, formatTime(shown), context.getString(source))
    }

    private fun seekingText(facts: FileFacts?): String {
        val exoPlayer = player
        val own = found
        return when {
            isSearching -> context.getString(R.string.tech_seek_searching)
            exoPlayer == null || !wasReady -> context.getString(R.string.tech_pending)
            exoPlayer.isCurrentMediaItemSeekable -> when {
                own == null -> context.getString(R.string.tech_seek_player)
                own.isForced -> context.getString(R.string.tech_seek_forced, own.index.size)
                else -> context.getString(R.string.tech_seek_index, own.index.size)
            }
            facts == null -> context.getString(R.string.tech_seek_none)
            facts.kind in INDEXED_KINDS -> context.getString(R.string.tech_seek_nothing_found)
            else -> context.getString(R.string.tech_seek_unsupported)
        }
    }

    private fun kindName(kind: ContainerKind): Int = when (kind) {
        ContainerKind.MP4 -> R.string.tech_kind_mp4
        ContainerKind.FRAGMENTED_MP4 -> R.string.tech_kind_fragmented
        ContainerKind.MATROSKA -> R.string.tech_kind_mkv
        ContainerKind.MPEG_TS -> R.string.tech_kind_ts
        ContainerKind.FLV -> R.string.tech_kind_flv
        ContainerKind.AVI -> R.string.tech_kind_avi
        ContainerKind.UNKNOWN -> R.string.tech_unknown
    }

    /** Die gewählte Spur, sonst die erste. */
    private fun formatOf(type: Int): Format? {
        val groups = player?.currentTracks?.groups.orEmpty().filter { it.type == type && it.length > 0 }
        for (group in groups) {
            for (index in 0 until group.length) if (group.isTrackSelected(index)) return group.getTrackFormat(index)
        }
        return groups.firstOrNull()?.getTrackFormat(0)
    }

    private fun videoText(): String {
        val format = formatOf(C.TRACK_TYPE_VIDEO) ?: return context.getString(R.string.tech_none)
        return listOfNotNull(
            codecName(format.sampleMimeType),
            format.codecs,
            if (format.width > 0 && format.height > 0) "${format.width} × ${format.height}" else null,
        ).joinToString(" · ")
    }

    private fun audioText(): String {
        val format = formatOf(C.TRACK_TYPE_AUDIO) ?: return context.getString(R.string.tech_none)
        return listOfNotNull(
            codecName(format.sampleMimeType),
            format.codecs,
            if (format.channelCount > 0) context.getString(R.string.tech_channels, format.channelCount) else null,
            if (format.sampleRate > 0) context.getString(R.string.tech_sample_rate, format.sampleRate) else null,
        ).joinToString(" · ")
    }

    // Meldungen

    private fun isParsingError(error: PlaybackException): Boolean =
        error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED ||
            error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED

    private fun checkFormats(tracks: Tracks) {
        if (tracks.isEmpty) return
        val hasVideo = tracks.containsType(C.TRACK_TYPE_VIDEO)
        val hasAudio = tracks.containsType(C.TRACK_TYPE_AUDIO)
        when {
            hasVideo && !tracks.isTypeSupported(C.TRACK_TYPE_VIDEO, true) -> {
                player?.pause()
                problem = PlayerProblem(
                    context.getString(R.string.problem_video_title),
                    context.getString(R.string.problem_video_text, formatName(tracks, C.TRACK_TYPE_VIDEO)),
                )
            }
            hasAudio && !ignoreMissingAudio && !tracks.isTypeSupported(C.TRACK_TYPE_AUDIO, true) -> {
                player?.pause()
                problem = PlayerProblem(
                    context.getString(R.string.problem_audio_title),
                    context.getString(R.string.problem_audio_text, formatName(tracks, C.TRACK_TYPE_AUDIO)),
                    canContinue = true,
                )
            }
        }
    }

    private fun reportError(error: PlaybackException) {
        val failedMime = (error as? ExoPlaybackException)?.rendererFormat?.sampleMimeType
        when (error.errorCode) {
            PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND,
            PlaybackException.ERROR_CODE_IO_NO_PERMISSION,
            PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
            -> showProblem(R.string.problem_missing_title, R.string.problem_missing_text)

            PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
            PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
            -> {
                val isAudio = MimeTypes.isAudio(failedMime)
                problem = PlayerProblem(
                    context.getString(if (isAudio) R.string.problem_audio_title else R.string.problem_video_title),
                    context.getString(
                        if (isAudio) R.string.problem_audio_failed_text else R.string.problem_video_text,
                        codecName(failedMime),
                    ),
                )
            }

            PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
            -> showProblem(R.string.problem_container_title, R.string.problem_container_text)

            else -> showProblem(R.string.problem_other_title, R.string.problem_other_text)
        }
    }

    private fun showProblem(title: Int, text: Int) {
        isBuffering = false
        problem = PlayerProblem(context.getString(title), context.getString(text))
    }

    // Beschriftungen

    private fun options(tracks: Tracks, type: Int): List<TrackOption> {
        val result = ArrayList<TrackOption>()
        for (group in tracks.groups) {
            if (group.type != type) continue
            for (index in 0 until group.length) {
                val format = group.getTrackFormat(index)
                result += TrackOption(
                    label = if (type == C.TRACK_TYPE_AUDIO) {
                        audioLabel(format, result.size + 1)
                    } else {
                        textLabel(format, result.size + 1)
                    },
                    selected = group.isTrackSelected(index),
                    supported = group.isTrackSupported(index, true),
                    group = group.mediaTrackGroup,
                    index = index,
                    language = format.language,
                    // Der Player setzt vor die Kennung noch eine Nummer.
                    isForcedFile = format.id?.contains(SUBTITLE_FILE_ID) == true &&
                        format.selectionFlags and C.SELECTION_FLAG_FORCED != 0,
                )
            }
        }
        return result
    }

    private fun audioLabel(format: Format, number: Int): String {
        val name = languageName(format.language) ?: format.label ?: context.getString(R.string.track_audio, number)
        val channels = when (format.channelCount) {
            1 -> context.getString(R.string.track_mono)
            2 -> context.getString(R.string.track_stereo)
            6 -> "5.1"
            8 -> "7.1"
            else -> null
        }
        return listOfNotNull(name, codecName(format.sampleMimeType), channels).joinToString(" · ")
    }

    private fun textLabel(format: Format, number: Int): String {
        val label = format.label
        if (!label.isNullOrBlank()) return label
        val name = languageName(format.language) ?: context.getString(R.string.track_text, number)
        val isForced = format.selectionFlags and C.SELECTION_FLAG_FORCED != 0
        return if (isForced) context.getString(R.string.track_forced, name) else name
    }

    private fun subtitleLabel(language: String?, forced: Boolean, fileName: String): String {
        val name = languageName(language) ?: fileName
        return if (forced) context.getString(R.string.track_forced, name) else name
    }

    private fun languageName(code: String?): String? {
        if (code.isNullOrBlank() || code == C.LANGUAGE_UNDETERMINED) return null
        val name = Locale.forLanguageTag(code).getDisplayLanguage(Locale.GERMAN)
        return name.takeIf { it.isNotBlank() }?.replaceFirstChar { it.titlecase(Locale.GERMAN) }
    }

    private fun formatName(tracks: Tracks, type: Int): String {
        val group = tracks.groups.firstOrNull { it.type == type && it.length > 0 }
        return codecName(group?.getTrackFormat(0)?.sampleMimeType)
    }

    private fun codecName(mimeType: String?): String =
        if (mimeType == null) context.getString(R.string.codec_unknown) else knownCodecName(mimeType)

    private fun knownCodecName(mimeType: String): String = when (mimeType) {
        MimeTypes.VIDEO_H264 -> "H.264"
        MimeTypes.VIDEO_H265 -> "H.265 (HEVC)"
        MimeTypes.VIDEO_AV1 -> "AV1"
        MimeTypes.VIDEO_VP9 -> "VP9"
        MimeTypes.VIDEO_MPEG2 -> "MPEG-2"
        MimeTypes.VIDEO_MP4V -> "MPEG-4 (Xvid/DivX)"
        MimeTypes.VIDEO_DOLBY_VISION -> "Dolby Vision"
        MimeTypes.AUDIO_AAC -> "AAC"
        MimeTypes.AUDIO_MPEG -> "MP3"
        MimeTypes.AUDIO_AC3 -> "Dolby Digital (AC-3)"
        MimeTypes.AUDIO_E_AC3, MimeTypes.AUDIO_E_AC3_JOC -> "Dolby Digital Plus (E-AC-3)"
        MimeTypes.AUDIO_TRUEHD -> "Dolby TrueHD"
        MimeTypes.AUDIO_DTS -> "DTS"
        MimeTypes.AUDIO_DTS_HD, MimeTypes.AUDIO_DTS_EXPRESS -> "DTS-HD"
        MimeTypes.AUDIO_FLAC -> "FLAC"
        MimeTypes.AUDIO_OPUS -> "Opus"
        MimeTypes.AUDIO_VORBIS -> "Vorbis"
        else -> mimeType.substringAfter('/').uppercase(Locale.ROOT)
    }

    companion object {
        const val SEEK_STEP_MS = 10_000L
        private const val TICK_MS = 500L
        private const val TICKS_PER_SAVE = 10
        private const val RESUME_REWIND_MS = 2_000L
        private const val COUNTDOWN_SECONDS = 10
        private const val NOTICE_MS = 4_000L

        /** Daran sind Untertitel aus einer Datei neben dem Video zu erkennen. */
        private const val SUBTITLE_FILE_ID = "srt-datei-"

        /** Formate, für die die App selbst Sprungstellen bauen kann. */
        private val INDEXED_KINDS = setOf(
            ContainerKind.FRAGMENTED_MP4,
            ContainerKind.MATROSKA,
            ContainerKind.MPEG_TS,
            ContainerKind.FLV,
        )
    }
}
