package edu.purdue.cs536.sgstream.protocol;

import java.util.ArrayDeque;

/**
 * BONUS-PartD "Adaptive Bitrate": picks the glasses' encoder bitrate from what the sender sees
 * of the network, sampled every {@link #SAMPLE_MS} ms. Plain Java (no Android), so it is unit
 * tested on the laptop.
 *
 * <p>The rule is AIMD, like TCP's own congestion control, but on the video's bitrate:
 * <ul>
 *   <li><b>Congested</b> when frames wait in the send queue (oldest older than
 *       {@link #QUEUE_DELAY_MS} ms, or {@link #QUEUE_FRAMES} or more queued), when frames were
 *       dropped since the last sample, or when the round-trip time (measured with the stream's
 *       own pings, so it includes data waiting in the socket) rises well above its recent
 *       minimum.</li>
 *   <li><b>Multiplicative decrease</b> on congestion: to 70% of the current bitrate, or to 85%
 *       of what actually got through in the last second if that is lower, then hold for
 *       {@link #HOLD_MS} ms so the change can take effect before reacting again.</li>
 *   <li><b>Additive increase</b> after {@link #STABLE_MS} ms without congestion: +8% of the
 *       maximum per second, back up to the configured bitrate.</li>
 * </ul>
 * The bitrate never goes below {@link #MIN_BPS} or above the configured maximum, and starts at
 * the maximum, so on a good network the stream is the same as without the option.
 */
public final class BitrateController {
    public static final int SAMPLE_MS = 500;
    public static final int MIN_BPS = 250_000;
    static final long QUEUE_DELAY_MS = 150;
    static final int QUEUE_FRAMES = 8;
    static final long HOLD_MS = 1000;
    static final long STABLE_MS = 2000;
    static final long STEP_MS = 1000;
    static final long RTT_WINDOW_MS = 10_000;
    static final long RTT_RISE_MS = 100;

    private final int maxBps;
    private int bitrate;
    private long lastDecreaseMs = Long.MIN_VALUE / 2;
    private long lastIncreaseMs = Long.MIN_VALUE / 2;
    private long stableSinceMs;
    private boolean started;
    /** Recent RTT samples (time, ms) for the baseline (minimum over {@link #RTT_WINDOW_MS}). */
    private final ArrayDeque<long[]> rtts = new ArrayDeque<>();
    private String lastReason = "start";

    public BitrateController(int maxBps) {
        this.maxBps = Math.max(MIN_BPS, maxBps);
        this.bitrate = this.maxBps;
    }

    public int bitrate() {
        return bitrate;
    }

    /** Why the bitrate last changed ("congested: queue 320 ms", "stable", ...). */
    public String lastReason() {
        return lastReason;
    }

    /** Back to the maximum (a new connection). */
    public void reset(long nowMs) {
        bitrate = maxBps;
        rtts.clear();
        stableSinceMs = nowMs;
        started = true;
        lastReason = "reset";
    }

    /**
     * One sample. Returns the new bitrate if it changed, else -1.
     *
     * @param queueFrames   frames waiting in the send queue
     * @param queueDelayMs  age of the oldest queued frame (0 if none)
     * @param rttMs         latest round-trip time, or -1 if unknown
     * @param dropped       frames were dropped since the last sample
     * @param sentBps       bits per second actually sent over the last second (0 if unknown)
     */
    public int update(long nowMs, int queueFrames, long queueDelayMs, long rttMs, boolean dropped, double sentBps) {
        if (!started) reset(nowMs);
        long baseRtt = baseRtt(nowMs, rttMs);
        String congestion = null;
        if (dropped) congestion = "frames dropped";
        else if (queueDelayMs > QUEUE_DELAY_MS) congestion = "queue " + queueDelayMs + " ms";
        else if (queueFrames >= QUEUE_FRAMES) congestion = "queue " + queueFrames + " frames";
        else if (rttMs >= 0 && baseRtt >= 0 && rttMs > baseRtt + RTT_RISE_MS && rttMs > 2 * baseRtt) {
            congestion = "rtt " + rttMs + " ms (base " + baseRtt + ")";
        }

        int next = bitrate;
        if (congestion != null) {
            stableSinceMs = nowMs;
            if (nowMs - lastDecreaseMs >= HOLD_MS) {
                double target = bitrate * 0.7;
                if (sentBps > 0) target = Math.min(target, sentBps * 0.85);
                next = (int) Math.max(MIN_BPS, target);
                lastDecreaseMs = nowMs;
                if (next != bitrate) lastReason = "congested: " + congestion;
            }
        } else if (bitrate < maxBps && queueFrames <= 2 && nowMs - stableSinceMs >= STABLE_MS
                && nowMs - lastIncreaseMs >= STEP_MS && nowMs - lastDecreaseMs >= HOLD_MS) {
            next = (int) Math.min(maxBps, bitrate + maxBps * 0.08);
            lastIncreaseMs = nowMs;
            lastReason = "stable";
        }
        if (next == bitrate) return -1;
        bitrate = next;
        return next;
    }

    /** Minimum RTT over the last {@link #RTT_WINDOW_MS} ms (including {@code rttMs}), or -1. */
    private long baseRtt(long nowMs, long rttMs) {
        if (rttMs >= 0) rtts.addLast(new long[] {nowMs, rttMs});
        while (!rtts.isEmpty() && nowMs - rtts.peekFirst()[0] > RTT_WINDOW_MS) rtts.removeFirst();
        long min = -1;
        for (long[] r : rtts) if (min < 0 || r[1] < min) min = r[1];
        return min;
    }
}
