package de.zivi.flimmerkiste.player

import android.content.Context
import android.media.AudioManager
import android.media.AudioRecordingConfiguration
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.Looper

/**
 * Meldet, ob gerade eine App das Mikrofon benutzt, etwa für Spracheingabe, Sprachnachricht oder Videoaufnahme.
 *
 * Bei Anrufen und vielen Apps regelt das schon Android über den Audiofokus. Manche nehmen aber auf, ohne ihn
 * anzufordern. Eine Berechtigung ist nicht nötig, und welche App aufnimmt, erfährt Flimmerkiste nicht.
 */
class MicrophoneWatcher(context: Context, private val onChange: (isInUse: Boolean) -> Unit) {
    private val audioManager = context.getSystemService(AudioManager::class.java)
    private var isInUse = false

    private val callback = object : AudioManager.AudioRecordingCallback() {
        override fun onRecordingConfigChanged(configs: List<AudioRecordingConfiguration>) = report(configs)
    }

    fun start() {
        val manager = audioManager ?: return
        manager.registerAudioRecordingCallback(callback, Handler(Looper.getMainLooper()))
        // Eine Aufnahme, die schon läuft, meldet Android nicht von selbst.
        report(manager.activeRecordingConfigurations)
    }

    fun stop() {
        audioManager?.unregisterAudioRecordingCallback(callback)
        isInUse = false
    }

    private fun report(configs: List<AudioRecordingConfiguration>) {
        val now = configs.any(::counts)
        if (now == isInUse) return
        isInUse = now
        onChange(now)
    }

    private fun counts(config: AudioRecordingConfiguration): Boolean {
        // Wem Android nur Stille gibt, der nimmt nicht wirklich auf.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && config.isClientSilenced) return false
        return config.clientAudioSource in SOURCES
    }

    private companion object {
        /** Ohne das ständige Lauschen auf „Hey Google“ und ohne Aufnahmen des Bildschirmtons. */
        val SOURCES = setOf(
            MediaRecorder.AudioSource.DEFAULT,
            MediaRecorder.AudioSource.MIC,
            MediaRecorder.AudioSource.CAMCORDER,
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            MediaRecorder.AudioSource.VOICE_COMMUNICATION,
            MediaRecorder.AudioSource.UNPROCESSED,
            MediaRecorder.AudioSource.VOICE_PERFORMANCE,
        )
    }
}

/**
 * Hält bei einer Aufnahme an und macht danach weiter. Reines Kotlin.
 *
 * Weiter geht es nur, wenn die App selbst angehalten hat und seitdem niemand anders entschieden hat.
 */
class RecordingPause {
    private var hasPaused = false

    /** Liefert true, wenn jetzt angehalten werden soll. */
    fun onStarted(willPlay: Boolean): Boolean {
        hasPaused = willPlay
        return willPlay
    }

    /** Liefert true, wenn es jetzt weitergehen soll. */
    fun onEnded(): Boolean = hasPaused.also { hasPaused = false }

    /** Jemand hat selbst auf Pause oder Wiedergabe getippt oder die Datei gewechselt. */
    fun onDecision() {
        hasPaused = false
    }
}
