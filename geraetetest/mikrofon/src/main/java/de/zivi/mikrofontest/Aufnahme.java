package de.zivi.mikrofontest;

import android.app.Activity;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.Bundle;
import android.os.Handler;

public class Aufnahme extends Activity {
    private AudioRecord recorder;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        int size = AudioRecord.getMinBufferSize(16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT) * 4;
        recorder = new AudioRecord(MediaRecorder.AudioSource.MIC, 16000, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT, size);
        recorder.startRecording();
        new Handler(getMainLooper()).postDelayed(this::finish, getIntent().getIntExtra("sekunden", 5) * 1000L);
    }

    @Override
    protected void onDestroy() {
        recorder.stop();
        recorder.release();
        super.onDestroy();
    }
}
