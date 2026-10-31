package edu.purdue.cs536.sgai.common;

/**
 * The glasses-phone link, shared by both apps.
 *
 * <p>The phone listens on {@link #CONTROL_PORT} (TCP) and broadcasts a beacon on
 * {@link #DISCOVERY_PORT} (UDP) so the glasses can find it on any shared Wi-Fi network or the
 * phone's hotspot. Over TCP both sides exchange one JSON object per line (UTF-8), each with a
 * {@code "type"} field:
 *
 * <pre>
 *   glasses -> phone   {"type":"hello","device":"INMO Air2","version":1}
 *   glasses -> phone   {"type":"ping"}                       every {@link #PING_INTERVAL_MS}
 *   phone -> glasses   {"type":"pong"}
 *   phone -> glasses   {"type":"state","auth":"signed_out"|"signed_in","message":"..."}
 *                      (signed_in = the phone is connected to Claude and ready for a session)
 * </pre>
 *
 * Either side drops the connection if it hears nothing for {@link #LINK_TIMEOUT_MS}; the
 * glasses then rediscover the phone and reconnect.
 *
 * <p>The ports differ from the Part A streaming app (8554/8555), so both can run side by side.
 */
public final class Link {
    public static final int CONTROL_PORT = 8650;
    public static final int DISCOVERY_PORT = 8651;
    public static final int PROTOCOL_VERSION = 1;

    public static final int PING_INTERVAL_MS = 2000;
    public static final int LINK_TIMEOUT_MS = 6000;
    public static final int BEACON_INTERVAL_MS = 1000;

    public static final String TYPE_HELLO = "hello";
    public static final String TYPE_PING = "ping";
    public static final String TYPE_PONG = "pong";
    public static final String TYPE_STATE = "state";

    public static final String AUTH_SIGNED_OUT = "signed_out";
    public static final String AUTH_SIGNED_IN = "signed_in";

    private static final String BEACON_PREFIX = "SGAI-PHONE";

    private Link() {}

    public static String beacon(int controlPort) {
        return BEACON_PREFIX + " " + controlPort;
    }

    /** Returns the control port announced by a beacon, or -1 if the datagram is not one. */
    public static int parseBeacon(String text) {
        String[] parts = text.trim().split("\\s+");
        if (parts.length != 2 || !parts[0].equals(BEACON_PREFIX)) return -1;
        try {
            int port = Integer.parseInt(parts[1]);
            return port > 0 && port < 65536 ? port : -1;
        } catch (NumberFormatException e) {
            return -1;
        }
    }
}
