package edu.purdue.cs536.sgai.common;

/**
 * Decides when the glasses should snap a photo by themselves.
 *
 * <p>Fed one tiny grayscale thumbnail ({@link #W}×{@link #H}, values 0-255) per camera preview
 * frame, it asks for a snap only when all of these hold:
 * <ol>
 *   <li><b>Steady view:</b> consecutive thumbnails have differed by less than
 *       {@link #MOTION_THRESHOLD} (mean absolute difference) for {@link #STABLE_MS}. Head turns
 *       and glances don't trigger anything; looking at something does.</li>
 *   <li><b>Something to read:</b> the thumbnail's contrast (standard deviation) is at least
 *       {@link #MIN_CONTRAST}, which rules out blank walls and dark views.</li>
 *   <li><b>Looks new:</b> its 64-bit difference hash (dHash) differs from the last snap's in at
 *       least {@link #CHANGE_BITS} bits. Comparing with the last <em>snap</em> (not the previous
 *       frame) means staring at the same slide never re-triggers.</li>
 *   <li><b>Not too often:</b> at least {@link #MIN_GAP_MS} since the last snap.</li>
 * </ol>
 * A small change, such as one new bullet, may not move the hash enough. So while the view stays
 * steady on readable content, it also asks for a <b>recheck</b> snap {@link #RECHECK_MS} after
 * the last snap, backing off (doubling, up to {@link #MAX_RECHECK_MS}) while rechecks keep
 * finding the same view. Any change-triggered or manual snap resets the backoff.
 *
 * <p>The phone then checks the photo's text, so a false trigger or a recheck costs a photo
 * upload, not a Claude call. Thread-safe.
 */
public final class ViewChangeDetector {
    public static final int W = 32;
    public static final int H = 24;

    /** Higher than for an unzoomed view: a 2x crop doubles the apparent head jitter. */
    public static final double MOTION_THRESHOLD = 8.0;
    public static final long STABLE_MS = 600;
    public static final double MIN_CONTRAST = 12.0;
    /**
     * At 2x zoom, small head movements on one slide shift the hash by 0-8 bits; a new slide
     * by 25+.
     */
    public static final int CHANGE_BITS = 14;
    public static final long MIN_GAP_MS = 3000;
    public static final long RECHECK_MS = 8000;
    public static final long MAX_RECHECK_MS = 32000;

    private int[] previous;
    private int[] latest;
    private long stableSince = -1;
    private long lastSnapAt = Long.MIN_VALUE / 2;
    private long lastSnapHash;
    private boolean haveSnap;
    private long recheckMs = RECHECK_MS;
    /** The trigger last returned by onFrame was a recheck (not a change). */
    private boolean recheckPending;

    // Last computed values, for logging/tuning.
    private double lastMotion;
    private double lastContrast;
    private int lastDistance = -1;

    /** Returns true if a snap should be taken now. Call {@link #snapped} when one is taken. */
    public synchronized boolean onFrame(int[] thumb, long nowMs) {
        double motion = previous == null ? Double.MAX_VALUE : meanAbsDiff(previous, thumb);
        previous = thumb;
        latest = thumb;
        lastMotion = motion;
        if (motion > MOTION_THRESHOLD) {
            stableSince = -1;
            return false;
        }
        if (stableSince < 0) stableSince = nowMs;
        if (nowMs - stableSince < STABLE_MS) return false;

        lastContrast = stddev(thumb);
        if (lastContrast < MIN_CONTRAST) return false;
        if (nowMs - lastSnapAt < MIN_GAP_MS) return false;

        lastDistance = haveSnap ? Long.bitCount(dHash(thumb) ^ lastSnapHash) : 64;
        if (lastDistance >= CHANGE_BITS) {
            recheckPending = false;
            return true;
        }
        if (nowMs - lastSnapAt >= recheckMs) {
            recheckPending = true;
            return true;
        }
        return false;
    }

    /** Records that a snap (automatic or manual) was taken of the current view. */
    public synchronized void snapped(long nowMs) {
        lastSnapAt = nowMs;
        if (latest != null) {
            lastSnapHash = dHash(latest);
            haveSnap = true;
        }
        stableSince = -1; // the view must settle again before the next automatic snap
        recheckMs = recheckPending ? Math.min(recheckMs * 2, MAX_RECHECK_MS) : RECHECK_MS;
        recheckPending = false;
    }

    /** Forgets the last snap (e.g. a new session started). */
    public synchronized void reset() {
        previous = null;
        latest = null;
        stableSince = -1;
        lastSnapAt = Long.MIN_VALUE / 2;
        haveSnap = false;
        recheckMs = RECHECK_MS;
        recheckPending = false;
    }

    public synchronized String debugState() {
        return String.format(java.util.Locale.US, "motion=%.1f contrast=%.1f distance=%d stable=%s recheck=%ds",
                lastMotion == Double.MAX_VALUE ? -1 : lastMotion, lastContrast, lastDistance, stableSince >= 0,
                recheckMs / 1000);
    }

    /**
     * Difference hash: shrink to 9×8 by area-averaging, then one bit per horizontally adjacent
     * pair ("is the left cell brighter?"). Robust to brightness changes and small shifts.
     */
    public static long dHash(int[] thumb) {
        double[] grid = new double[9 * 8];
        for (int gy = 0; gy < 8; gy++) {
            int y0 = gy * H / 8, y1 = (gy + 1) * H / 8;
            for (int gx = 0; gx < 9; gx++) {
                int x0 = gx * W / 9, x1 = Math.max(x0 + 1, (gx + 1) * W / 9);
                double sum = 0;
                for (int y = y0; y < y1; y++) for (int x = x0; x < x1; x++) sum += thumb[y * W + x];
                grid[gy * 9 + gx] = sum / ((y1 - y0) * (x1 - x0));
            }
        }
        long hash = 0;
        for (int gy = 0; gy < 8; gy++) {
            for (int gx = 0; gx < 8; gx++) {
                hash <<= 1;
                if (grid[gy * 9 + gx] > grid[gy * 9 + gx + 1]) hash |= 1;
            }
        }
        return hash;
    }

    static double meanAbsDiff(int[] a, int[] b) {
        long sum = 0;
        for (int i = 0; i < a.length; i++) sum += Math.abs(a[i] - b[i]);
        return sum / (double) a.length;
    }

    static double stddev(int[] a) {
        double mean = 0;
        for (int v : a) mean += v;
        mean /= a.length;
        double var = 0;
        for (int v : a) var += (v - mean) * (v - mean);
        return Math.sqrt(var / a.length);
    }
}
