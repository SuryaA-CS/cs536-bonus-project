package edu.purdue.cs536.sgstream.protocol;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class BitrateControllerTest {
    private static final int MAX = 2_000_000;

    @Test
    public void staysAtMaximumOnAGoodNetwork() {
        BitrateController c = new BitrateController(MAX);
        for (long t = 0; t < 30_000; t += BitrateController.SAMPLE_MS) {
            assertEquals(-1, c.update(t, 1, 40, 30, false, 2_000_000));
        }
        assertEquals(MAX, c.bitrate());
    }

    @Test
    public void cutsQuicklyWhenTheQueueBuildsThenHolds() {
        BitrateController c = new BitrateController(MAX);
        c.update(0, 1, 30, 30, false, 2_000_000);
        // Queue backs up: one cut to 85% of what got through (lower than 70%).
        int first = c.update(500, 12, 400, 300, false, 1_000_000);
        assertEquals(850_000, first);
        // Still congested 500 ms later: held (the cut needs time to act).
        assertEquals(-1, c.update(1000, 12, 400, 300, false, 900_000));
        // After the hold: cut again.
        assertEquals((int) (850_000 * 0.7), c.update(1500, 12, 400, 300, false, 900_000));
    }

    @Test
    public void neverGoesBelowTheMinimum() {
        BitrateController c = new BitrateController(MAX);
        for (long t = 0; t < 60_000; t += BitrateController.SAMPLE_MS) {
            c.update(t, 20, 900, 800, true, 100_000);
        }
        assertEquals(BitrateController.MIN_BPS, c.bitrate());
    }

    @Test
    public void recoversSlowlyOnceStable() {
        BitrateController c = new BitrateController(MAX);
        c.update(0, 1, 30, 30, false, 0);
        c.update(500, 0, 0, 30, true, 0); // a drop: 70% of max
        assertEquals(1_400_000, c.bitrate());
        long t = 1000;
        // Nothing for the first 2 s of calm.
        for (; t < 2500; t += 500) assertEquals(-1, c.update(t, 0, 0, 30, false, 1_400_000));
        // Then +8% of max per second, up to the maximum.
        int prev = c.bitrate();
        int steps = 0;
        for (; t < 30_000; t += 500) {
            int r = c.update(t, 0, 0, 30, false, c.bitrate());
            if (r > 0) {
                assertTrue(r > prev);
                assertTrue(r - prev <= MAX * 0.08 + 1);
                prev = r;
                steps++;
            }
        }
        assertEquals(MAX, c.bitrate());
        assertEquals(4, steps); // 1.4 -> 2.0 Mbps in steps of 160 kbps
    }

    @Test
    public void risingRttAloneCountsAsCongestion() {
        BitrateController c = new BitrateController(MAX);
        for (long t = 0; t < 5000; t += 500) c.update(t, 0, 0, 40, false, 2_000_000);
        // RTT jumps from 40 ms to 250 ms (data waiting in the socket): cut.
        assertTrue(c.update(5000, 0, 0, 250, false, 2_000_000) > 0);
        assertTrue(c.bitrate() < MAX);
        assertTrue(c.lastReason().startsWith("congested: rtt"));
    }
}
