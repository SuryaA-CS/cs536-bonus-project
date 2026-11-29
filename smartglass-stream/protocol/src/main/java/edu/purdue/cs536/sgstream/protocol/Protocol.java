package edu.purdue.cs536.sgstream.protocol;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Wire protocol shared by the glasses (sender), the phone (relay) and the laptop tools.
 *
 * <p>A framed stream starts with the 4-byte {@link #MAGIC}, followed by {@link Packet}s.
 * Each packet has a fixed 28-byte big-endian header:
 *
 * <pre>
 *   u8  type          HELLO / CONFIG / FRAME
 *   u8  flags         bit0 = key frame
 *   u16 reserved
 *   i32 seq           frame sequence number assigned by the glasses (0 for non-frames)
 *   i64 ptsUs         encoder presentation timestamp (camera clock)
 *   i64 wallClockUs   estimated capture time on the glasses' wall clock (epoch micros)
 *   i32 length        payload length
 * </pre>
 *
 * Messages flowing back (phone to glasses) start with one byte: {@link #CTRL_REQUEST_KEYFRAME},
 * {@link #CTRL_HEARTBEAT}, or {@link #CTRL_PONG} followed by two i64s (echoed glasses send
 * time, phone receive time) answering a {@link #TYPE_PING} packet.
 *
 * <p>Part C evaluation traces: {@link #CTRL_TRACE_START} followed by a hex-encoded label (see
 * {@link #encodeTraceStart}) asks the glasses to trace under that label; {@link #CTRL_TRACE_STOP}
 * asks them to stop and send their trace files back as {@link #TYPE_TRACE_FILE} packets
 * (payload: file name, '\n', contents) followed by one {@link #TYPE_TRACE_DONE}. Labels are hex
 * so that glasses builds that don't know these messages ignore every byte of them.
 *
 * <p>Clock sync: the glasses ping once a second and estimate the phone-minus-glasses clock
 * offset NTP-style from the lowest-RTT sample. Once synced, frames carry
 * {@link #FLAG_CLOCK_SYNCED} and their {@code wallClockUs} is in the phone's clock.
 */
public final class Protocol {
    /** Phone listens here for the glasses' stream. */
    public static final int GLASS_INGEST_PORT = 8554;
    /** Phone broadcasts its presence on this UDP port. */
    public static final int DISCOVERY_PORT = 8555;
    /** Phone serves raw Annex-B H.264 here (for ffplay/VLC). */
    public static final int LAPTOP_RAW_PORT = 9000;
    /** Phone serves the framed protocol here (for laptop/sgstream_client.py). */
    public static final int LAPTOP_FRAMED_PORT = 9001;

    public static final byte[] MAGIC = {'S', 'G', 'S', '1'};
    public static final String BEACON_PREFIX = "SGSTREAM-PHONE";

    public static final byte TYPE_HELLO = 1;
    public static final byte TYPE_CONFIG = 2;
    public static final byte TYPE_FRAME = 3;
    /**
     * Clock-sync request, never relayed: glasses to phone, and laptop to phone on the framed
     * port. wallClockUs = sender's send time.
     */
    public static final byte TYPE_PING = 4;
    /** Phone to laptop answer to a TYPE_PING: ptsUs = echoed send time, wallClockUs = phone receive time. */
    public static final byte TYPE_PONG = 5;
    /** Glasses to phone, after {@link #CTRL_TRACE_STOP}: one trace file (name, '\n', contents). */
    public static final byte TYPE_TRACE_FILE = 6;
    /** Glasses to phone: all trace files have been sent. */
    public static final byte TYPE_TRACE_DONE = 7;

    public static final int FLAG_KEYFRAME = 1;
    /** wallClockUs has been converted to the phone's clock. */
    public static final int FLAG_CLOCK_SYNCED = 2;

    public static final int CTRL_REQUEST_KEYFRAME = 'K';
    /** Sent by the phone every {@link #HEARTBEAT_INTERVAL_MS} so the glasses notice a dead link. */
    public static final int CTRL_HEARTBEAT = 'H';
    public static final int HEARTBEAT_INTERVAL_MS = 1000;
    public static final int HEARTBEAT_TIMEOUT_MS = 5000;
    public static final int CTRL_PONG = 'P';
    /** Phone to glasses: start tracing; followed by 4 hex digits (label length) and the hex label. */
    public static final int CTRL_TRACE_START = 'T';
    /** Phone to glasses: stop tracing and send the trace files. */
    public static final int CTRL_TRACE_STOP = 'S';
    /**
     * BONUS-PartD, phone to glasses: the sender options, followed by one ASCII digit '0'-'3'
     * (bit 0 = adaptive bitrate, bit 1 = age-based drops). A digit is not a control byte, so
     * glasses builds without the options read both bytes and ignore them.
     */
    public static final int CTRL_OPTIONS = 'O';
    public static final int OPTION_ADAPTIVE_BITRATE = 1;
    public static final int OPTION_AGE_DROPS = 2;
    public static final int PING_INTERVAL_MS = 1000;

    public static final int HEADER_SIZE = 28;
    public static final int MAX_PAYLOAD = 8 * 1024 * 1024;

    public static final int NAL_SPS = 7;
    public static final int NAL_PPS = 8;

    private Protocol() {}

    public static void writeMagic(OutputStream out) throws IOException {
        out.write(MAGIC);
    }

    public static void readMagic(DataInputStream in) throws IOException {
        byte[] got = new byte[MAGIC.length];
        in.readFully(got);
        if (!Arrays.equals(got, MAGIC)) {
            throw new IOException("Bad stream magic: " + Arrays.toString(got));
        }
    }

    public static String beacon(int ingestPort) {
        return BEACON_PREFIX + " " + ingestPort;
    }

    /** Returns the ingest port announced by a beacon, or -1 if the datagram is not a beacon. */
    public static int parseBeacon(String text) {
        String[] parts = text.trim().split("\\s+");
        if (parts.length != 2 || !parts[0].equals(BEACON_PREFIX)) {
            return -1;
        }
        try {
            return Integer.parseInt(parts[1]);
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /** HELLO payloads are "key=value" pairs separated by ';'. */
    public static byte[] encodeHello(Map<String, String> fields) {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> e : fields.entrySet()) {
            if (sb.length() > 0) sb.append(';');
            sb.append(e.getKey()).append('=').append(e.getValue());
        }
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    public static Map<String, String> decodeHello(byte[] payload) {
        Map<String, String> fields = new LinkedHashMap<>();
        for (String pair : new String(payload, StandardCharsets.UTF_8).split(";")) {
            int eq = pair.indexOf('=');
            if (eq > 0) fields.put(pair.substring(0, eq), pair.substring(eq + 1));
        }
        return fields;
    }

    /** Splits an Annex-B buffer into NAL units, each returned with its start code. */
    public static List<byte[]> splitAnnexB(byte[] data) {
        List<Integer> starts = new ArrayList<>();
        for (int i = 0; i + 3 <= data.length; i++) {
            if (data[i] == 0 && data[i + 1] == 0) {
                if (data[i + 2] == 1) {
                    starts.add(i);
                    i += 2;
                } else if (i + 4 <= data.length && data[i + 2] == 0 && data[i + 3] == 1) {
                    starts.add(i);
                    i += 3;
                }
            }
        }
        List<byte[]> units = new ArrayList<>();
        for (int k = 0; k < starts.size(); k++) {
            int from = starts.get(k);
            int to = k + 1 < starts.size() ? starts.get(k + 1) : data.length;
            units.add(Arrays.copyOfRange(data, from, to));
        }
        return units;
    }

    /** NAL unit type of a unit that begins with a 3- or 4-byte start code. */
    public static int nalType(byte[] unit) {
        int offset = unit.length > 3 && unit[2] == 1 ? 3 : 4;
        return offset < unit.length ? unit[offset] & 0x1f : -1;
    }

    /**
     * The PPS Android's AVC encoders produce for Baseline profile: pps_id 0, sps_id 0, CAVLC,
     * QP offsets 0, deblocking filter control present.
     */
    static final byte[] DEFAULT_BASELINE_PPS = {0, 0, 0, 1, 0x68, (byte) 0xce, 0x3c, (byte) 0x80};

    private static final int PROFILE_BASELINE = 66;

    /**
     * Works around the INMO Air2's Unisoc encoder (OMX.sprd.h264.encoder), which in
     * ByteBuffer-input mode emits a valid SPS followed by a corrupt PPS (a copy of the first
     * four SPS bytes, i.e. a second NAL of type 7). If a Baseline config has an SPS but no PPS,
     * the standard Baseline PPS is substituted. Returns {@code csd} itself if nothing was wrong.
     */
    public static byte[] repairCodecConfig(byte[] csd) {
        byte[] sps = null;
        boolean hasPps = false;
        for (byte[] unit : splitAnnexB(csd)) {
            int type = nalType(unit);
            if (type == NAL_SPS && sps == null) sps = unit;
            if (type == NAL_PPS) hasPps = true;
        }
        if (sps == null || hasPps) return csd;
        int header = sps[2] == 1 ? 3 : 4;
        if (sps.length <= header + 1 || (sps[header + 1] & 0xff) != PROFILE_BASELINE) return csd;
        byte[] fixed = Arrays.copyOf(sps, sps.length + DEFAULT_BASELINE_PPS.length);
        System.arraycopy(DEFAULT_BASELINE_PPS, 0, fixed, sps.length, DEFAULT_BASELINE_PPS.length);
        return fixed;
    }

    /** The bytes of a {@link #CTRL_TRACE_START} message for {@code label}. */
    public static byte[] encodeTraceStart(String label) {
        byte[] utf8 = label.getBytes(StandardCharsets.UTF_8);
        StringBuilder b = new StringBuilder().append((char) CTRL_TRACE_START);
        b.append(String.format(java.util.Locale.US, "%04x", utf8.length));
        for (byte x : utf8) b.append(String.format(java.util.Locale.US, "%02x", x & 0xff));
        return b.toString().getBytes(StandardCharsets.US_ASCII);
    }

    /** Reads the label of a {@link #CTRL_TRACE_START} message whose first byte was already read. */
    public static String readTraceStart(DataInputStream in) throws IOException {
        int n = Integer.parseInt(readAscii(in, 4), 16);
        String hex = readAscii(in, 2 * n);
        byte[] utf8 = new byte[n];
        for (int i = 0; i < n; i++) utf8[i] = (byte) Integer.parseInt(hex.substring(2 * i, 2 * i + 2), 16);
        return new String(utf8, StandardCharsets.UTF_8);
    }

    private static String readAscii(DataInputStream in, int n) throws IOException {
        byte[] b = new byte[n];
        in.readFully(b);
        return new String(b, StandardCharsets.US_ASCII);
    }

    /** The two bytes of a {@link #CTRL_OPTIONS} message. */
    public static byte[] encodeOptions(boolean adaptiveBitrate, boolean ageDrops) {
        int bits = (adaptiveBitrate ? OPTION_ADAPTIVE_BITRATE : 0) | (ageDrops ? OPTION_AGE_DROPS : 0);
        return new byte[] {(byte) CTRL_OPTIONS, (byte) ('0' + bits)};
    }

    /** Reads the option bits of a {@link #CTRL_OPTIONS} message whose first byte was already read. */
    public static int readOptions(DataInputStream in) throws IOException {
        int d = in.readUnsignedByte() - '0';
        if (d < 0 || d > 3) throw new IOException("bad options byte");
        return d;
    }

    /** A {@link #TYPE_TRACE_FILE} packet. */
    public static Packet traceFile(String name, byte[] contents) {
        byte[] head = (name + "\n").getBytes(StandardCharsets.UTF_8);
        byte[] payload = Arrays.copyOf(head, head.length + contents.length);
        System.arraycopy(contents, 0, payload, head.length, contents.length);
        return new Packet(TYPE_TRACE_FILE, 0, 0, 0, System.currentTimeMillis() * 1000, payload);
    }
}
