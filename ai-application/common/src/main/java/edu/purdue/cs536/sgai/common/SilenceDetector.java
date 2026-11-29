package edu.purdue.cs536.sgai.common;

/**
 * Ends a voice recording the user forgot to finish (normally they end it with a second
 * long-press): after {@link #SILENCE_MS} without speech, long enough that pauses for thought
 * mid-question don't cut them off. Fed 16-bit mono PCM as it is recorded, it
 * splits it into {@link #FRAME_MS} frames and compares each frame's loudness with a running
 * estimate of the background noise:
 * <ul>
 *   <li>speech starts once {@link #SPEECH_FRAMES} frames are {@link #SPEECH_DB} above the noise;</li>
 *   <li>after speech, {@link #SILENCE_MS} of frames less than {@link #QUIET_DB} above the noise
 *       ends the recording ({@link State#DONE});</li>
 *   <li>no speech within {@link #NO_SPEECH_MS} gives up ({@link State#NO_SPEECH}).</li>
 * </ul>
 * The noise estimate follows the quietest recent frames: it drops at once and rises slowly, so
 * a lecture hall's steady hum raises it while speech doesn't. Frames of digital silence (a
 * microphone still starting up delivers zeros for a fraction of a second) are left out of it,
 * so they can't make the room's normal noise look like speech. Not thread-safe.
 */
public final class SilenceDetector {
    public enum State { WAITING, SPEAKING, DONE, NO_SPEECH }

    public static final int FRAME_MS = 20;
    public static final double SPEECH_DB = 12;
    public static final double QUIET_DB = 7;
    public static final int SPEECH_FRAMES = 4;
    public static final long SILENCE_MS = 10_000;
    public static final long NO_SPEECH_MS = 10_000;
    /** How fast the noise estimate may rise, per frame (= 2.5 dB/s). */
    private static final double NOISE_RISE_DB = 0.05;
    /** Below this a frame is silence whatever the noise estimate (digital silence, a muted mic). */
    private static final double FLOOR_DB = -70;

    private final int frameSamples;
    private int filled;
    private double sumSquares;
    private long elapsedMs;
    private double noiseDb = Double.NaN;
    private int loudFrames;
    private long quietMs;
    private State state = State.WAITING;
    private double lastDb = FLOOR_DB;

    public SilenceDetector(int sampleRate) {
        frameSamples = sampleRate * FRAME_MS / 1000;
    }

    /** Feeds little-endian 16-bit samples; returns the state after them. */
    public State feed(byte[] pcm, int length) {
        for (int i = 0; i + 1 < length && !finished(); i += 2) {
            int sample = (short) ((pcm[i] & 0xff) | (pcm[i + 1] << 8));
            sumSquares += (double) sample * sample;
            if (++filled == frameSamples) {
                frame(sumSquares / frameSamples);
                filled = 0;
                sumSquares = 0;
            }
        }
        return state;
    }

    public State state() {
        return state;
    }

    public boolean finished() {
        return state == State.DONE || state == State.NO_SPEECH;
    }

    /** For logging/tuning: last frame level and noise estimate, dBFS. */
    public String debugState() {
        return String.format(java.util.Locale.US, "%s level=%.0f dB noise=%.0f dB", state, lastDb, noiseDb);
    }

    private void frame(double meanSquare) {
        elapsedMs += FRAME_MS;
        double db = meanSquare <= 0 ? FLOOR_DB : Math.max(FLOOR_DB, 10 * Math.log10(meanSquare / (32768.0 * 32768.0)));
        lastDb = db;
        if (db <= FLOOR_DB) { // digital silence: not the room's noise, and not speech
            if (state == State.WAITING && elapsedMs >= NO_SPEECH_MS) state = State.NO_SPEECH;
            if (state == State.SPEAKING && (quietMs += FRAME_MS) >= SILENCE_MS) state = State.DONE;
            return;
        }
        if (Double.isNaN(noiseDb) || db < noiseDb) {
            noiseDb = db;
        } else if (state != State.SPEAKING || db < noiseDb + QUIET_DB) {
            noiseDb += NOISE_RISE_DB; // don't let the user's own voice raise the estimate
        }
        boolean loud = db > FLOOR_DB && db >= noiseDb + SPEECH_DB;
        boolean quiet = db <= FLOOR_DB || db < noiseDb + QUIET_DB;

        if (state == State.WAITING) {
            loudFrames = loud ? loudFrames + 1 : 0;
            if (loudFrames >= SPEECH_FRAMES) {
                state = State.SPEAKING;
                quietMs = 0;
            } else if (elapsedMs >= NO_SPEECH_MS) {
                state = State.NO_SPEECH;
            }
        } else if (state == State.SPEAKING) {
            quietMs = quiet ? quietMs + FRAME_MS : 0;
            if (quietMs >= SILENCE_MS) state = State.DONE;
        }
    }
}
