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
import androidx.media3.common.Tracks
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.extractor.DefaultExtractorsFactory
import de.zivi.flimmerkiste.AppContainer
import de.zivi.flimmerkiste.R
import de.zivi.flimmerkiste.data.Episode
import de.zivi.flimmerkiste.data.TitleKind
import de.zivi.flimmerkiste.data.TitleView
import de.zivi.flimmerkiste.data.VideoFile
import de.zivi.flimmerkiste.data.VideoProbe
import de.zivi.flimmerkiste.data.WatchLogic
import de.zivi.flimmerkiste.ui.episodeCode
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
)

/**
 * Steuert den ExoPlayer und stellt seinen Zustand für die Oberfläche bereit.
 * Alle Aufrufe kommen aus dem Hauptthread.
 */
class PlayerSession(
    private val context: Context,
    private val container: AppContainer,
    private val scope: CoroutineScope,
    private val titleId: String,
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

    val currentFileId: String get() = fileId

    private val subtitleCache = SubtitleCache(context)
    private var view: TitleView? = null
    private var current: VideoFile? = null
    private var isOpened = false
    private var wasReady = false
    private var playWhenOpened = true
    private var ignoreMissingAudio = false

    /** Stand beim Öffnen. Ohne Springen darf ihn keine frühere Stelle ersetzen. 0 nach "Von vorn". */
    private var savedPositionMs = 0L
    private var tickJob: Job? = null
    private var loadJob: Job? = null
    private var countdownJob: Job? = null
    private var durationJob: Job? = null
    private var noticeJob: Job? = null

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
        exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters.buildUpon()
            .setPreferredAudioLanguage("de")
            .build()
        exoPlayer.addListener(listener)
        player = exoPlayer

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

    fun onStop() {
        val exoPlayer = player ?: return
        save()
        val upcoming = next
        if (countdown != null && upcoming != null) {
            // Beim Zurückkehren geht es mit der nächsten Folge weiter, aber erst auf Knopfdruck.
            fileId = upcoming.file.id
            playWhenOpened = false
        } else {
            playWhenOpened = exoPlayer.playWhenReady && exoPlayer.playbackState != Player.STATE_ENDED
        }
        cancelCountdown()
        tickJob?.cancel()
        loadJob?.cancel()
        durationJob?.cancel()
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
        hideNotice()
        isOpened = false
        wasReady = false
        isBuffering = true
        problem = null
        ignoreMissingAudio = false
        audioTracks = emptyList()
        textTracks = emptyList()
        current = file
        fileId = file.id
        updateHeadings(file)

        val saved = container.progress.load()[file.progressKey]
        savedPositionMs = if (startOver) 0L else saved?.positionMs ?: 0L
        val start = (savedPositionMs - RESUME_REWIND_MS).coerceAtLeast(0L)
        startOver = false
        positionMs = start
        durationMs = saved?.durationMs ?: 0L

        val subtitles = subtitleCache.prepare(file.subtitles).map { prepared ->
            MediaItem.SubtitleConfiguration.Builder(prepared.uri)
                .setMimeType(MimeTypes.APPLICATION_SUBRIP)
                .setLanguage(prepared.source.language)
                .setLabel(subtitleLabel(prepared.source.language, prepared.source.forced, prepared.source.name))
                .build()
        }
        // Nur Dateien ohne brauchbares Verzeichnis bekommen eigene Sprungstellen. Alles andere läuft wie gewohnt.
        val index = container.seekIndexes.get(file)
        val extractors = if (index == null) DefaultExtractorsFactory() else IndexedExtractorsFactory(index)
        val exoPlayer = player ?: return
        // Eine Auswahl von Hand gilt nur für die eine Datei. Die bevorzugte Sprache bleibt bestehen.
        exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters.buildUpon()
            .clearOverrides()
            .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false)
            .build()
        val mediaItem = MediaItem.Builder()
            .setUri(Uri.parse(file.uri))
            .setSubtitleConfigurations(subtitles)
            .build()
        exoPlayer.setMediaSource(DefaultMediaSourceFactory(context, extractors).createMediaSource(mediaItem), start)
        exoPlayer.playWhenReady = playWhenOpened
        playWhenOpened = true
        exoPlayer.prepare()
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

    fun togglePlay() {
        val exoPlayer = player ?: return
        cancelCountdown()
        if (exoPlayer.playbackState == Player.STATE_ENDED) {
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
        seekTo(exoPlayer.currentPosition + offsetMs)
    }

    fun seekTo(targetMs: Long) {
        val exoPlayer = player ?: return
        cancelCountdown()
        if (isOpened && !exoPlayer.isCurrentMediaItemSeekable) {
            // Der Player würde sonst an den Anfang zurückfallen.
            showNotice(R.string.player_no_seeking)
            return
        }
        val upper = playerDuration(exoPlayer) ?: durationMs.takeIf { it > 0 } ?: Long.MAX_VALUE
        exoPlayer.seekTo(targetMs.coerceIn(0L, upper))
        updatePosition()
    }

    private fun showNotice(text: Int) {
        noticeJob?.cancel()
        notice = text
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
        // Ganz anhalten: So kann die alte Datei keine Position mehr melden, während die neue vorbereitet wird.
        player?.stop()
        isOpened = false
        playWhenOpened = true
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

    fun selectAudio(option: TrackOption) = select(option, C.TRACK_TYPE_AUDIO)

    /** null schaltet die Untertitel aus. */
    fun selectText(option: TrackOption?) {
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

    // Zustand

    private fun updatePosition() {
        val exoPlayer = player ?: return
        if (!isOpened) return
        positionMs = exoPlayer.currentPosition.coerceAtLeast(0L)
        playerDuration(exoPlayer)?.let { durationMs = it }
    }

    /** null, solange der Player keine brauchbare Dauer kennt. */
    private fun playerDuration(exoPlayer: ExoPlayer): Long? =
        exoPlayer.duration.takeIf { it != C.TIME_UNSET && it > 0 }

    /** Läuft einmal je geöffneter Datei, sobald das erste Bild bereitsteht. */
    private fun onFirstReady() {
        val exoPlayer = player ?: return
        val file = current ?: return
        if (savedPositionMs > 0 && !exoPlayer.isCurrentMediaItemSeekable) showNotice(R.string.player_no_seeking)
        // Mit eigenen Sprungstellen ist die Dauer meist schon dabei.
        if (playerDuration(exoPlayer) != null) return
        durationJob?.cancel()
        durationJob = scope.launch {
            val uri = Uri.parse(file.uri)
            // Bei MP4 in Stücken nennt Android keine brauchbare Dauer. Deshalb zählt zuerst die eigene Rechnung.
            // Für alle anderen Dateien liefert sie schnell null.
            val measured = context.contentResolver.fragmentedMp4DurationMs(uri)
                ?: VideoProbe.durationMs(context, uri)
                ?: return@launch
            val running = player ?: return@launch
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
        if (!isOpened) return
        container.scope.launch { container.progress.setWatched(listOf(file), true) }
        // Danach darf ein verspätetes Speichern den Eintrag nicht mehr ändern.
        isOpened = false
        if (durationMs > 0) positionMs = durationMs
        if (next == null) {
            isFinished = true
            return
        }
        if (container.settings.value?.autoplayNext == false) return
        countdownJob?.cancel()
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
            if (!isPlaying) save()
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            isBuffering = playbackState == Player.STATE_BUFFERING
            when (playbackState) {
                Player.STATE_READY -> {
                    isOpened = true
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
            checkFormats(tracks)
        }

        override fun onPlayerError(error: PlaybackException) {
            isBuffering = false
            reportError(error)
        }
    }

    // Meldungen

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
    }
}
