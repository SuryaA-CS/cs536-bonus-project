package edu.purdue.cs536.sgstream.protocol;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;

/** One message of the framed stream. See {@link Protocol} for the header layout. */
public final class Packet {
    public final byte type;
    public final int flags;
    public final int seq;
    public final long ptsUs;
    public final long wallClockUs;
    public final byte[] payload;

    public Packet(byte type, int flags, int seq, long ptsUs, long wallClockUs, byte[] payload) {
        this.type = type;
        this.flags = flags;
        this.seq = seq;
        this.ptsUs = ptsUs;
        this.wallClockUs = wallClockUs;
        this.payload = payload;
    }

    public static Packet hello(byte[] payload) {
        return new Packet(Protocol.TYPE_HELLO, 0, 0, 0, System.currentTimeMillis() * 1000, payload);
    }

    public static Packet config(byte[] csd, long ptsUs) {
        return new Packet(Protocol.TYPE_CONFIG, 0, 0, ptsUs, System.currentTimeMillis() * 1000, csd);
    }

    public static Packet ping(long sendWallClockUs) {
        return new Packet(Protocol.TYPE_PING, 0, 0, 0, sendWallClockUs, new byte[0]);
    }

    public boolean isClockSynced() {
        return (flags & Protocol.FLAG_CLOCK_SYNCED) != 0;
    }

    public boolean isKeyFrame() {
        return (flags & Protocol.FLAG_KEYFRAME) != 0;
    }

    public void writeTo(OutputStream out) throws IOException {
        ByteBuffer header = ByteBuffer.allocate(Protocol.HEADER_SIZE);
        header.put(type).put((byte) flags).putShort((short) 0)
                .putInt(seq).putLong(ptsUs).putLong(wallClockUs).putInt(payload.length);
        out.write(header.array());
        out.write(payload);
    }

    public static Packet readFrom(DataInputStream in) throws IOException {
        byte[] raw = new byte[Protocol.HEADER_SIZE];
        in.readFully(raw);
        ByteBuffer header = ByteBuffer.wrap(raw);
        byte type = header.get();
        int flags = header.get() & 0xff;
        header.getShort();
        int seq = header.getInt();
        long ptsUs = header.getLong();
        long wallClockUs = header.getLong();
        int length = header.getInt();
        if (length < 0 || length > Protocol.MAX_PAYLOAD) {
            throw new IOException("Bad payload length " + length);
        }
        byte[] payload = new byte[length];
        in.readFully(payload);
        return new Packet(type, flags, seq, ptsUs, wallClockUs, payload);
    }
}
