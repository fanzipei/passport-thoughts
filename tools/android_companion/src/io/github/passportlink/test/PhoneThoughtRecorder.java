package io.github.passportlink.test;

import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.Handler;

import java.io.ByteArrayOutputStream;
import java.io.IOException;

final class PhoneThoughtRecorder {
    interface Listener {
        void finished(PhoneThoughtRecorder recorder, byte[] audio);
    }

    private static final int SAMPLE_RATE = 16000;
    private final Handler main;
    private final Listener listener;
    private volatile boolean stopping;

    PhoneThoughtRecorder(Handler main, Listener listener) {
        this.main = main;
        this.listener = listener;
    }

    void start() { new Thread(this::record, "Thought microphone").start(); }
    void stop() { stopping = true; }
    boolean isStopping() { return stopping; }

    private void record() {
        byte[] audio = null;
        AudioRecord recorder = null;
        try {
            int minimum = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT);
            if (minimum <= 0) throw new IOException("16 kHz microphone unavailable");
            if (stopping) return;
            recorder = new AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, Math.max(3200, minimum));
            if (recorder.getState() != AudioRecord.STATE_INITIALIZED) throw new IOException("Microphone unavailable");
            recorder.startRecording();
            if (recorder.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING)
                throw new IOException("Microphone did not start");
            ByteArrayOutputStream encoded = new ByteArrayOutputStream();
            short[] pcm = new short[640];
            int first = 0;
            boolean hasFirst = false;
            while (!stopping && encoded.size() < ThoughtAudio.MAX_BYTES) {
                int count = recorder.read(pcm, 0, pcm.length, AudioRecord.READ_NON_BLOCKING);
                if (count < 0) throw new IOException("Microphone read failed");
                if (count == 0) Thread.sleep(15);
                for (int i = 0; i < count && encoded.size() < ThoughtAudio.MAX_BYTES; i++) {
                    if (hasFirst) encoded.write(ThoughtAudio.encodeMuLaw((first + pcm[i]) / 2));
                    else first = pcm[i];
                    hasFirst = !hasFirst;
                }
            }
            audio = encoded.toByteArray();
        } catch (IOException | IllegalStateException | IllegalArgumentException | SecurityException |
                 InterruptedException error) {
            android.util.Log.w("PassportAudio", "Phone recording stopped: " + error.getClass().getSimpleName());
        } finally {
            if (recorder != null) recorder.release();
            byte[] result = audio;
            main.post(() -> listener.finished(this, result));
        }
    }
}
