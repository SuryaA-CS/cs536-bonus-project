package edu.purdue.cs536.sgai.common;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class LinkTest {
    @Test
    public void beaconRoundTrip() {
        assertEquals(Link.CONTROL_PORT, Link.parseBeacon(Link.beacon(Link.CONTROL_PORT)));
    }

    @Test
    public void rejectsOtherDatagrams() {
        assertEquals(-1, Link.parseBeacon("SGSTREAM-PHONE 8554")); // the Part A app's beacon
        assertEquals(-1, Link.parseBeacon("SGAI-PHONE notaport"));
        assertEquals(-1, Link.parseBeacon("SGAI-PHONE 70000"));
        assertEquals(-1, Link.parseBeacon(""));
    }
}
