package edu.purdue.cs536.sgai.phone;

import android.content.Context;
import android.content.Intent;
import android.media.AudioFormat;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import edu.purdue.cs536.sgai.common.Link;

/**
 * Transcribes a voice request while it is recorded. The glasses stream their microphone audio
 * here; it is fed straight into Android's speech recognizer (Google's, on-device on a Pixel)
 * through a pipe ({@link RecognizerIntent#EXTRA_AUDIO_SOURCE}, Android 13+), so the words are
 * recognised as they are spoken and the final text is ready moments after the user stops.
 *
 * <p>The glasses decide when the question is over (they stop after the user's speech ends), so
 * the recognizer runs a <em>segmented session</em> over the whole stream: it reports each
 * stretch of speech between pauses as a segment ({@code onSegmentResults}), and the text is all
 * segments joined. Should a recognizer still finish early (some give up after a moment of
 * silence, before the user has started talking), it is started again on the ongoing audio.
 *
 * <p>All audio is also kept in memory (at most {@link Link#VOICE_MAX_MS}, under 1 MB): if the
 * on-device recognizer can't start, the same audio is replayed into the standard recognizer.
 * Calls may come from any thread; recognizer work runs on the main thread.
 */
final class VoiceInput {
    private static final String TAG = "SGAI.VoiceInput";
    /** After the audio ends, how long to wait for the final text before using the partial one. */
    private static final long FINAL_TIMEOUT_MS = 4000;
    /**
     * A restarted recognizer is first fed this much of the latest audio (0.5 s), covering what was
     * said while it restarted; the previous one stopped on silence, so this is mostly silence.
     */
    private static final int RESUME_OVERLAP_BYTES = Link.VOICE_SAMPLE_RATE * 2 / 2;
    /** Restarts per request, against a recognizer that fails instantly over and over. */
    private static final int MAX_RESTARTS = 20;

    interface Listener {
        /** The words so far (main thread). */
        void onVoicePartial(int id, String text);

        /** The final words, or "" if nothing was understood (main thread). Called once per id. */
        void onVoiceResult(int id, String text);
    }

    private final Context context;
    private final Listener listener;
    private final Handler main = new Handler(Looper.getMainLooper());
    /** Writes audio into the recognizer's pipe, in order, off the main thread. */
    private final ExecutorService writer = Executors.newSingleThreadExecutor(r -> new Thread(r, "voice-audio"));

    /** The current request; set by {@link #start} so audio arriving right after it is kept. */
    private volatile int id;
    /** The request whose recording has ended; set at once by {@link #end}, before the pipe closes. */
    private volatile int endedId;
    // Main thread only.
    private SpeechRecognizer recognizer;
    /**
     * The pipe's read end, handed to the recognizer. startListening() passes it to the service
     * asynchronously, so it stays open until that recognizer is destroyed.
     */
    private ParcelFileDescriptor readEnd;
    private boolean onDevice;
    private boolean audioEnded;
    private boolean delivered;
    private int restarts;
    /** Text of the recognizer runs that have finished, and the current run's latest guess. */
    private final StringBuilder heard = new StringBuilder();
    private String partial = "";
    private final Runnable finalTimeout = () -> deliver(heardSoFar());

    // Writer thread only (besides start/replay, which hand over through the writer).
    private final ByteArrayOutputStream audio = new ByteArrayOutputStream();
    private OutputStream pipe;

    VoiceInput(Context context, Listener listener) {
        this.context = context.getApplicationContext();
        this.listener = listener;
    }

    static boolean supported(Context context) {
        return Build.VERSION.SDK_INT >= 33 && SpeechRecognizer.isRecognitionAvailable(context);
    }

    /** Starts transcribing request {@code id}; any earlier one is abandoned. */
    void start(int id) {
        this.id = id;
        writer.execute(() -> {
            audio.reset();
            closePipe();
        });
        main.post(() -> {
            if (id != this.id) return;
            cancelRecognizer();
            audioEnded = false;
            delivered = false;
            restarts = 0;
            heard.setLength(0);
            partial = "";
            boolean onDeviceAvailable = Build.VERSION.SDK_INT >= 33
                    && SpeechRecognizer.isOnDeviceRecognitionAvailable(context);
            startRecognizer(onDeviceAvailable, false);
        });
    }

    /** Audio from the glasses: 16 kHz mono 16-bit PCM. */
    void audio(int id, byte[] pcm) {
        writer.execute(() -> {
            if (id != this.id) return;
            audio.write(pcm, 0, pcm.length);
            write(pcm);
        });
    }

    /** The recording ended; the recognizer finishes with the audio it has. */
    void end(int id) {
        endedId = id;
        writer.execute(() -> {
            if (id == this.id) closePipe();
        });
        main.post(() -> {
            if (id != this.id || delivered) return;
            audioEnded = true;
            main.removeCallbacks(finalTimeout);
            main.postDelayed(finalTimeout, FINAL_TIMEOUT_MS);
        });
    }

    /** Abandons request {@code id} (no result is delivered). */
    void cancel(int id) {
        main.post(() -> {
            if (id != this.id) return;
            delivered = true;
            cancelRecognizer();
            writer.execute(this::closePipe);
        });
    }

    void shutdown() {
        main.post(this::cancelRecognizer);
        writer.shutdownNow();
    }

    /**
     * Main thread. {@code resume}: carry on from the latest audio (after a run ended); otherwise
     * feed everything recorded so far.
     */
    private void startRecognizer(boolean useOnDevice, boolean resume) {
        ParcelFileDescriptor[] fds;
        try {
            fds = ParcelFileDescriptor.createPipe();
        } catch (IOException e) {
            Log.e(TAG, "pipe failed", e);
            deliver("");
            return;
        }
        readEnd = fds[0];
        onDevice = useOnDevice;
        recognizer = useOnDevice ? SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
                : SpeechRecognizer.createSpeechRecognizer(context);
        int requestId = id;
        recognizer.setRecognitionListener(new Callbacks(requestId));

        Intent intent = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag());
        intent.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
        intent.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, fds[0]);
        intent.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT);
        intent.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1);
        intent.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, Link.VOICE_SAMPLE_RATE);
        // Keep recognising across pauses until the audio ends, reporting each segment.
        intent.putExtra(RecognizerIntent.EXTRA_SEGMENTED_SESSION, RecognizerIntent.EXTRA_AUDIO_SOURCE);
        recognizer.startListening(intent);
        Log.i(TAG, "request " + requestId + ": listening (" + (useOnDevice ? "on-device" : "standard") + " recognizer)");

        OutputStream out = new ParcelFileDescriptor.AutoCloseOutputStream(fds[1]);
        boolean ended = audioEnded;
        writer.execute(() -> {
            closePipe();
            pipe = out;
            byte[] all = audio.toByteArray(); // what was recorded before this recognizer started
            int from = resume ? Math.max(0, all.length - RESUME_OVERLAP_BYTES) : 0;
            write(java.util.Arrays.copyOfRange(all, from, all.length));
            if (ended) closePipe();
        });
    }

    /** Writer thread. */
    private void write(byte[] pcm) {
        if (pipe == null || pcm.length == 0) return;
        try {
            pipe.write(pcm);
        } catch (IOException e) {
            closePipe(); // the recognizer stopped reading (it has its result)
        }
    }

    /** Writer thread. */
    private void closePipe() {
        if (pipe == null) return;
        try {
            pipe.close();
        } catch (IOException ignored) {
        }
        pipe = null;
    }

    /** Main thread. */
    private void cancelRecognizer() {
        main.removeCallbacks(finalTimeout);
        if (recognizer != null) {
            recognizer.destroy();
            recognizer = null;
        }
        if (readEnd != null) {
            try {
                readEnd.close();
            } catch (IOException ignored) {
            }
            readEnd = null;
        }
    }

    /** Main thread. */
    private void deliver(String text) {
        if (delivered) return;
        delivered = true;
        cancelRecognizer();
        writer.execute(this::closePipe);
        listener.onVoiceResult(id, text == null ? "" : text.trim());
    }

    /** Main thread. */
    private String heardSoFar() {
        return join(heard.toString(), partial);
    }

    /** Joins two segments; mid-sentence, the second one's capital ("between The ...") is lowered. */
    static String join(String a, String b) {
        a = a.trim();
        b = b.trim();
        if (a.isEmpty()) return b;
        if (b.isEmpty()) return a;
        char last = a.charAt(a.length() - 1);
        boolean sentenceEnded = last == '.' || last == '?' || last == '!';
        boolean capitalWord = b.length() > 1 && Character.isUpperCase(b.charAt(0)) && Character.isLowerCase(b.charAt(1));
        if (!sentenceEnded && capitalWord) b = Character.toLowerCase(b.charAt(0)) + b.substring(1);
        return a + " " + b;
    }

    /**
     * Main thread: a recognizer run finished with {@code text}. Deliver if the recording is over;
     * otherwise keep listening with a fresh run.
     */
    private void runFinished(String text) {
        String all = join(heard.toString(), text);
        heard.setLength(0);
        heard.append(all);
        partial = "";
        if (audioEnded || endedId == id) {
            deliver(all);
            return;
        }
        cancelRecognizer();
        if (restarts++ < MAX_RESTARTS) {
            startRecognizer(onDevice, true);
        } else {
            Log.w(TAG, "request " + id + ": recognizer keeps stopping; waiting for the recording to end");
        }
    }

    private static String best(Bundle results) {
        ArrayList<String> list = results == null ? null
                : results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
        return list == null || list.isEmpty() || list.get(0) == null ? "" : list.get(0);
    }

    private final class Callbacks implements RecognitionListener {
        private final int requestId;

        Callbacks(int requestId) {
            this.requestId = requestId;
        }

        private boolean current() {
            return requestId == id && !delivered;
        }

        @Override
        public void onPartialResults(Bundle results) {
            String text = best(results);
            if (!current() || text.isEmpty()) return;
            partial = text;
            listener.onVoicePartial(requestId, heardSoFar());
        }

        @Override
        public void onEndOfSpeech() {}

        @Override
        public void onSegmentResults(Bundle segmentResults) {
            if (!current()) return;
            String text = best(segmentResults);
            if (text.isEmpty()) text = partial;
            String all = join(heard.toString(), text);
            heard.setLength(0);
            heard.append(all);
            partial = "";
            listener.onVoicePartial(requestId, all);
        }

        @Override
        public void onEndOfSegmentedSession() {
            if (current()) runFinished("");
        }

        @Override
        public void onResults(Bundle results) {
            if (!current()) return;
            String text = best(results);
            runFinished(text.isEmpty() ? partial : text);
        }

        @Override
        public void onError(int error) {
            if (!current()) return;
            Log.w(TAG, "request " + requestId + ": recognizer error " + error + (onDevice ? " (on-device)" : ""));
            boolean heardNothing = error == SpeechRecognizer.ERROR_NO_MATCH
                    || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT;
            if (onDevice && !heardNothing && partial.isEmpty() && heard.length() == 0) {
                cancelRecognizer();
                startRecognizer(false, false); // the standard recognizer, fed the audio so far
                return;
            }
            runFinished(partial);
        }

        @Override
        public void onReadyForSpeech(Bundle params) {}

        @Override
        public void onBeginningOfSpeech() {}

        @Override
        public void onRmsChanged(float rmsdB) {}

        @Override
        public void onBufferReceived(byte[] buffer) {}

        @Override
        public void onEvent(int eventType, Bundle params) {}
    }
}
