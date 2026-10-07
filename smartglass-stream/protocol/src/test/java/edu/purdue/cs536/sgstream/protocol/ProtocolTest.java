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
}
