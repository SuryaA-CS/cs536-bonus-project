package edu.purdue.cs536.sgstream.protocol;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.util.List;
import org.junit.Test;

public class ProtocolTest {
    @Test
    public void packetRoundTrip() throws Exception {
        Packet sent = new Packet(Protocol.TYPE_FRAME, Protocol.FLAG_KEYFRAME, 42, 123456789L,
                1_700_000_000_000_000L, new byte[] {0, 0, 0, 1, 0x65, 7, 8});
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        Protocol.writeMagic(bytes);
        sent.writeTo(bytes);
        assertEquals(Protocol.MAGIC.length + Protocol.HEADER_SIZE + 7, bytes.size());

        DataInputStream in = new DataInputStream(new ByteArrayInputStream(bytes.toByteArray()));
        Protocol.readMagic(in);
        Packet got = Packet.readFrom(in);
        assertEquals(sent.type, got.type);
        assertTrue(got.isKeyFrame());
        assertEquals(42, got.seq);
        assertEquals(sent.ptsUs, got.ptsUs);
        assertEquals(sent.wallClockUs, got.wallClockUs);
        assertArrayEquals(sent.payload, got.payload);
    }

    @Test
    public void helloRoundTrip() {
        StreamInfo info = StreamInfo.fromHello(new StreamInfo(1280, 720, 30, 2_000_000, "Air2").toHello());
        assertEquals(1280, info.width);
        assertEquals(720, info.height);
        assertEquals(30, info.fps);
        assertEquals(2_000_000, info.bitrateBps);
        assertEquals("Air2", info.device);
    }

    @Test
    public void splitsSpsAndPps() {
        byte[] csd = {0, 0, 0, 1, 0x67, 1, 2, 0, 0, 1, 0x68, 3};
        List<byte[]> units = Protocol.splitAnnexB(csd);
        assertEquals(2, units.size());
        assertEquals(Protocol.NAL_SPS, Protocol.nalType(units.get(0)));
        assertEquals(Protocol.NAL_PPS, Protocol.nalType(units.get(1)));
        assertArrayEquals(new byte[] {0, 0, 1, 0x68, 3}, units.get(1));
    }

    @Test
    public void repairsAir2CodecConfig() {
        // Exactly what the INMO Air2 encoder emitted: SPS, then a bogus "PPS" (type 7 again).
        byte[] sps = {0, 0, 0, 1, 0x67, 0x42, (byte) 0xc0, 0x29, (byte) 0xe9, 0x00, (byte) 0xa0, 0x0b,
                0x64, 0x02, (byte) 0xc2, 0x21, 0x1a, (byte) 0x80};
        byte[] broken = new byte[sps.length + 8];
        System.arraycopy(sps, 0, broken, 0, sps.length);
        System.arraycopy(new byte[] {0, 0, 0, 1, 0x67, 0x42, (byte) 0xc0, 0x29}, 0, broken, sps.length, 8);

        List<byte[]> units = Protocol.splitAnnexB(Protocol.repairCodecConfig(broken));
        assertEquals(2, units.size());
        assertArrayEquals(sps, units.get(0));
        assertArrayEquals(Protocol.DEFAULT_BASELINE_PPS, units.get(1));
    }

    @Test
    public void leavesValidCodecConfigAlone() {
        byte[] csd = {0, 0, 0, 1, 0x67, 0x42, 1, 2, 0, 0, 0, 1, 0x68, 3};
        assertTrue(csd == Protocol.repairCodecConfig(csd));
    }

    @Test
    public void beacon() {
        assertEquals(8554, Protocol.parseBeacon(Protocol.beacon(8554)));
        assertEquals(-1, Protocol.parseBeacon("something else"));
    }

    @Test
    public void traceStartRoundTripsAndOldGlassesIgnoreIt() throws java.io.IOException {
        String label = "run1_PAL3.0_KHP-é";
        byte[] msg = Protocol.encodeTraceStart(label);
        assertEquals(Protocol.CTRL_TRACE_START, msg[0]);
        for (int i = 1; i < msg.length; i++) { // only lowercase hex after the first byte
            assertTrue((msg[i] >= '0' && msg[i] <= '9') || (msg[i] >= 'a' && msg[i] <= 'f'));
        }
        DataInputStream in = new DataInputStream(
                new ByteArrayInputStream(java.util.Arrays.copyOfRange(msg, 1, msg.length)));
        assertEquals(label, Protocol.readTraceStart(in));
    }

    @Test
    public void traceFilePacketCarriesNameAndContents() {
        Packet p = Protocol.traceFile("glass_stats.csv", "a,b\n1,2\n".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        assertEquals(Protocol.TYPE_TRACE_FILE, p.type);
        assertEquals("glass_stats.csv\na,b\n1,2\n",
                new String(p.payload, java.nio.charset.StandardCharsets.UTF_8));
    }

    @Test
    public void optionsRoundTripAndAreNotControlBytes() throws java.io.IOException {
        for (int bits = 0; bits < 4; bits++) {
            byte[] msg = Protocol.encodeOptions((bits & 1) != 0, (bits & 2) != 0);
            assertEquals(2, msg.length);
            assertEquals(Protocol.CTRL_OPTIONS, msg[0]);
            // Older glasses read the digit as a (unknown, ignored) control byte.
            int digit = msg[1];
            assertTrue(digit != Protocol.CTRL_REQUEST_KEYFRAME && digit != Protocol.CTRL_HEARTBEAT
                    && digit != Protocol.CTRL_PONG && digit != Protocol.CTRL_TRACE_START
                    && digit != Protocol.CTRL_TRACE_STOP && digit != Protocol.CTRL_OPTIONS);
            java.io.DataInputStream in = new java.io.DataInputStream(new java.io.ByteArrayInputStream(msg, 1, 1));
            assertEquals(bits, Protocol.readOptions(in));
        }
    }
}
