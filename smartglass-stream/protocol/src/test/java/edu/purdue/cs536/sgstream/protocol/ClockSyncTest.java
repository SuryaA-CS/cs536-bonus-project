package edu.purdue.cs536.sgstream.protocol;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class ClockSyncTest {
    @Test
    public void usesLowestRttSample() {
        ClockSync sync = new ClockSync();
        assertFalse(sync.isSynced());
        // Remote clock is 5 s ahead. Symmetric 10 ms RTT: exact estimate.
        sync.addSample(1_000_000, 5_000_000 + 1_005_000, 1_010_000);
        // Asymmetric 200 ms RTT (slow return path) would skew the estimate; must be ignored.
        sync.addSample(2_000_000, 5_000_000 + 2_005_000, 2_200_000);
        assertTrue(sync.isSynced());
        assertEquals(5_000_000, sync.offsetUs());
        assertEquals(200_000, sync.lastRttUs());
    }
}
