package edu.purdue.cs536.sgai.common;

import static org.junit.Assert.assertEquals;

import edu.purdue.cs536.sgai.common.SilenceDetector.State;
import java.util.Random;
import org.junit.Test;

public class SilenceDetectorTest {
    private static final int RATE = 16000;
    private final Random random = new Random(1);

    /** {@code ms} of audio: noise at about {@code noiseDb} dBFS plus, if speech, a loud warbling tone. */
    private byte[] audio(int ms, double noiseDb, boolean speech) {
        int n = RATE * ms / 1000;
        byte[] out = new byte[n * 2];
        double noise = 32768 * Math.pow(10, noiseDb / 20);
        for (int i = 0; i < n; i++) {
            double v = random.nextGaussian() * noise;
            if (speech) v += 8000 * Math.sin(2 * Math.PI * (180 + 60 * Math.sin(i / 800.0)) * i / RATE);
            short s = (short) Math.max(-32768, Math.min(32767, Math.round(v)));
            out[2 * i] = (byte) s;
            out[2 * i + 1] = (byte) (s >> 8);
        }
        return out;
    }

    /** Feeds audio in 100 ms chunks like the glasses do; returns the elapsed ms when it finished, or -1. */
    private static long feed(SilenceDetector d, long startMs, byte[] audio) {
        int chunk = RATE / 10 * 2;
        for (int off = 0; off < audio.length; off += chunk) {
            byte[] part = java.util.Arrays.copyOfRange(audio, off, Math.min(audio.length, off + chunk));
            if (d.feed(part, part.length) != State.WAITING && d.finished()) return startMs + off / 32;
        }
        return -1;
    }

    @Test
    public void stopsTenSecondsAfterSpeech() {
        SilenceDetector d = new SilenceDetector(RATE);
        assertEquals(-1, feed(d, 0, audio(500, -55, false)));
        assertEquals(-1, feed(d, 500, audio(3000, -55, true)));
        assertEquals(State.SPEAKING, d.state());
        long done = feed(d, 3500, audio(12_000, -55, false));
        assertEquals(State.DONE, d.state());
        assertEquals(3500 + SilenceDetector.SILENCE_MS, done, 150);
    }

    @Test
    public void pausesForThoughtDontStopIt() {
        SilenceDetector d = new SilenceDetector(RATE);
        for (int phrase = 0; phrase < 3; phrase++) {
            assertEquals(-1, feed(d, 0, audio(1500, -50, true)));
            assertEquals(-1, feed(d, 0, audio(5000, -50, false))); // a 5 s pause mid-question
        }
        assertEquals(State.SPEAKING, d.state());
    }

    @Test
    public void startingToTalkRightAwayIsHeard() {
        SilenceDetector d = new SilenceDetector(RATE);
        feed(d, 0, audio(2000, -50, true)); // no quiet lead-in to learn the noise from
        feed(d, 2000, audio(300, -50, false));
        feed(d, 2300, audio(1000, -50, true));
        assertEquals(State.SPEAKING, d.state());
        feed(d, 3300, audio(11_000, -50, false));
        assertEquals(State.DONE, d.state());
    }

    @Test
    public void silenceGivesUpAfterTenSeconds() {
        SilenceDetector d = new SilenceDetector(RATE);
        long done = feed(d, 0, audio(12_000, -50, false));
        assertEquals(State.NO_SPEECH, d.state());
        assertEquals(SilenceDetector.NO_SPEECH_MS, done, 150);
    }

    @Test
    public void steadyLoudBackgroundIsNotSpeech() {
        SilenceDetector d = new SilenceDetector(RATE);
        feed(d, 0, audio(12_000, -25, false)); // a noisy room: loud but steady
        assertEquals(State.NO_SPEECH, d.state());
    }

    @Test
    public void micStartUpSilenceIsNotMistakenForTheRoomNoise() {
        SilenceDetector d = new SilenceDetector(RATE);
        feed(d, 0, new byte[RATE / 2 * 2]); // 0.5 s of zeros while the mic starts
        feed(d, 500, audio(4000, -50, false)); // then an ordinary room
        assertEquals(State.WAITING, d.state());
        feed(d, 4500, audio(2000, -50, true)); // the user starts talking late
        assertEquals(State.SPEAKING, d.state());
        feed(d, 6500, audio(11_000, -50, false));
        assertEquals(State.DONE, d.state());
    }
}
