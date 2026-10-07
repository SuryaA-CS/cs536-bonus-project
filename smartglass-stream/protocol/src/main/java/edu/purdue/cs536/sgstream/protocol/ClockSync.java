package edu.purdue.cs536.sgstream.protocol;

import java.util.ArrayDeque;

/**
 * NTP-style offset estimate between two wall clocks from ping/pong exchanges. Keeps the last
 * {@link #WINDOW} samples and trusts the one with the smallest round-trip time, since its
 * offset error is bounded by RTT/2. Thread-safe.
 */
public final class ClockSync {
    static final int WINDOW = 16;

    private static final class Sample {
        final long offsetUs;
        final long rttUs;

        Sample(long offsetUs, long rttUs) {
            this.offsetUs = offsetUs;
            this.rttUs = rttUs;
        }
    }

    private final ArrayDeque<Sample> samples = new ArrayDeque<>();
    private Sample best;
    private long lastRttUs = -1;

    /**
     * @param t0 local send time, @param t1 remote receive time, @param t3 local receive time
     *     (all epoch micros; t1 in the remote clock).
     */
    public synchronized void addSample(long t0, long t1, long t3) {
        long rtt = t3 - t0;
        if (rtt < 0) return;
        lastRttUs = rtt;
        samples.addLast(new Sample(t1 - (t0 + t3) / 2, rtt));
        if (samples.size() > WINDOW) samples.removeFirst();
        best = null;
        for (Sample s : samples) {
            if (best == null || s.rttUs < best.rttUs) best = s;
        }
    }

    public synchronized void reset() {
        samples.clear();
        best = null;
        lastRttUs = -1;
    }

    public synchronized boolean isSynced() {
        return best != null;
    }

    /** remote clock minus local clock, in microseconds (0 until synced). */
    public synchronized long offsetUs() {
        return best == null ? 0 : best.offsetUs;
    }

    /** RTT of the most recent exchange, or -1. */
    public synchronized long lastRttUs() {
        return lastRttUs;
    }
}
