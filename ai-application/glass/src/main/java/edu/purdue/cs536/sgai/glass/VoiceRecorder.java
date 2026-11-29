package edu.purdue.cs536.sgai.glass;

import android.annotation.SuppressLint;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.SystemClock;
import android.util.Log;

import edu.purdue.cs536.sgai.common.Link;
import edu.purdue.cs536.sgai.common.SilenceDetector;

/**
 * Records one voice request from the glasses' microphone: 16 kHz mono 16-bit PCM, handed out
 * in {@link Link#VOICE_CHUNK_MS} chunks as it is recorded. The user ends it with a second
 * long-press ({@link #stop}); otherwise it stops after a long silence ({@link SilenceDetector}),
 * and in any case at {@link Link#VOICE_MAX_MS}.
 */
final class VoiceRecorder {
    private static final String TAG = "SGAI.VoiceRecorder";

    interface Listener {
        /** A chunk of audio (recorder thread). */
        void onAudio(byte[] pcm);

        /**
         * Recording ended (recorder thread), once: "silence", "no_speech", "limit", "error", or
         * the reason passed to {@link #stop}. {@code endedAtMs}: when it ended (wall clock), e.g.
         * the moment of the second long-press.
         */
        void onStopped(String reason, long endedAtMs);
    }

    private final Listener listener;
    private volatile String stopReason;
    private volatile long stopRequestedAt;
    private Thread thread;

    VoiceRecorder(Listener listener) {
        this.listener = listener;
    }

    @SuppressLint("MissingPermission") // the caller checks RECORD_AUDIO
    void start() {
        thread = new Thread(this::record, "voice-recorder");
        thread.start();
    }

    /** Ends the recording early. */
    void stop(String reason) {
        if (stopReason == null) {
            stopRequestedAt = System.currentTimeMillis();
            stopReason = reason;
        }
    }

    @SuppressLint("MissingPermission")
    private void record() {
        int rate = Link.VOICE_SAMPLE_RATE;
        int chunkBytes = rate * 2 * Link.VOICE_CHUNK_MS / 1000;
        int min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
        AudioRecord rec;
        try {
            // MIC, not VOICE_RECOGNITION: on the Air2 that one is a separate, near-silent input
            // (measured: speech at -21 dBFS on MIC, -68 dBFS on VOICE_RECOGNITION).
            rec = new AudioRecord(MediaRecorder.AudioSource.MIC, rate,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, Math.max(min, chunkBytes * 4));
        } catch (IllegalArgumentException | SecurityException e) {
            Log.e(TAG, "no microphone", e);
            listener.onStopped("error", System.currentTimeMillis());
            return;
        }
        if (rec.getState() != AudioRecord.STATE_INITIALIZED) {
            Log.e(TAG, "microphone failed to initialize");
            rec.release();
            listener.onStopped("error", System.currentTimeMillis());
            return;
        }
        SilenceDetector silence = new SilenceDetector(rate);
        String reason = null;
        long endedAt = 0;
        long started = SystemClock.elapsedRealtime();
        long nextLog = started;
        try {
            rec.startRecording();
            while (reason == null) {
                byte[] chunk = new byte[chunkBytes];
                int got = 0;
                while (got < chunkBytes && stopReason == null) {
                    int n = rec.read(chunk, got, chunkBytes - got);
                    if (n < 0) throw new IllegalStateException("read error " + n);
                    got += n;
                }
                if (got > 0) {
                    listener.onAudio(got == chunkBytes ? chunk : java.util.Arrays.copyOf(chunk, got));
                    silence.feed(chunk, got);
                }
                long now = SystemClock.elapsedRealtime();
                if (now >= nextLog) { // for tuning SilenceDetector's thresholds
                    Log.d(TAG, "silence detector: " + silence.debugState());
                    nextLog = now + 1000;
                }
                if (stopReason != null) {
                    reason = stopReason;
                    endedAt = stopRequestedAt;
                } else if (silence.state() == SilenceDetector.State.DONE) reason = "silence";
                else if (silence.state() == SilenceDetector.State.NO_SPEECH) reason = "no_speech";
                else if (now - started >= Link.VOICE_MAX_MS) reason = "limit";
            }
        } catch (IllegalStateException e) {
            Log.e(TAG, "recording failed", e);
            reason = "error";
        } finally {
            try {
                rec.stop();
            } catch (IllegalStateException ignored) {
            }
            rec.release();
        }
        Log.i(TAG, "recorded " + (SystemClock.elapsedRealtime() - started) + " ms, stopped: " + reason);
        listener.onStopped(reason, endedAt != 0 ? endedAt : System.currentTimeMillis());
    }
}
