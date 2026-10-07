package edu.purdue.cs536.sgstream.protocol;

/**
 * Counts events and bytes between calls to {@link #sample()}, and optionally averages a
 * latency value reported with each event. Thread-safe.
 */
public final class RateMeter {
    public static final class Rate {
        public final double perSecond;
        public final double bitsPerSecond;
        /** Average latency of the events in the window, or NaN if none reported one. */
        public final double avgLatencyMs;

        Rate(double perSecond, double bitsPerSecond, double avgLatencyMs) {
            this.perSecond = perSecond;
            this.bitsPerSecond = bitsPerSecond;
            this.avgLatencyMs = avgLatencyMs;
        }
    }

    private long count;
    private long bytes;
    private double latencySumMs;
    private long latencyCount;
    private long lastNanos = System.nanoTime();

    public synchronized void add(int byteCount) {
        count++;
        bytes += byteCount;
    }

    public synchronized void add(int byteCount, double latencyMs) {
        add(byteCount);
        latencySumMs += latencyMs;
        latencyCount++;
    }

    public synchronized Rate sample() {
        long now = System.nanoTime();
        double seconds = Math.max(1e-3, (now - lastNanos) / 1e9);
        Rate rate = new Rate(count / seconds, bytes * 8 / seconds,
                latencyCount == 0 ? Double.NaN : latencySumMs / latencyCount);
        count = 0;
        bytes = 0;
        latencySumMs = 0;
        latencyCount = 0;
        lastNanos = now;
        return rate;
    }
}
