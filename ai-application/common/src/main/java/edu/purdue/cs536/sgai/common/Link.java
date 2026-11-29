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
 *   glasses -> phone   {"type":"ping","t0":1730000000000}    every {@link #PING_INTERVAL_MS}
 *   phone -> glasses   {"type":"pong","t0":...,"t":...}      t = phone clock (ms), for clock sync
 *   phone -> glasses   {"type":"state","auth":"signed_out"|"signed_in","message":"..."}
 *                      (signed_in = the phone is connected to Claude and ready for a session)
 *
 *   phone -> glasses   {"type":"session","active":true|false,"title":"...","auto":true,"zoom":2.0,"eval":"run"}
 *   glasses -> phone   {"type":"snap","id":7,"auto":true,"jpeg":"<base64>","width":1440,"height":1080}
 *   phone -> glasses   {"type":"snap_received","id":7,"snap":4,"queued":1}   snap = the phone's number for it
 *   phone -> glasses   {"type":"snap_result","id":7,"snap":4,"kind":"NEW"|"UPDATED"|"SAME"|"BACK"|"NO_SLIDE",
 *                       "ref":2,"message":"..."}
 *   phone -> glasses   {"type":"notes","op":"start"|"delta"|"done"|"error","snap":3,"text":"..."}
 *   phone -> glasses   {"type":"notes","op":"history","items":[{"snap":1,"text":"...","status":"done"},...]}
 *                      (notes "start" and history items carry "prompt":"..." for voice requests)
 *
 *   Voice request (right-temple long-press):
 *   glasses -> phone   {"type":"voice","op":"start","id":8}
 *   glasses -> phone   {"type":"snap","id":8,"voice":8,...}            the photo taken at the press
 *   glasses -> phone   {"type":"voice","op":"audio","id":8,"pcm":"<base64>"}   every {@link #VOICE_CHUNK_MS}
 *   phone -> glasses   {"type":"voice","op":"partial","id":8,"text":"..."}     live transcript
 *   glasses -> phone   {"type":"voice","op":"stop","id":8,"reason":"press"|"silence"|"limit"|"no_speech"}
 *   glasses -> phone   {"type":"voice","op":"cancel","id":8}    no photo, or the mic failed
 *   phone -> glasses   {"type":"voice","op":"final","id":8,"text":"...","snap":12}   sent to Claude as snap 12
 *   phone -> glasses   {"type":"voice","op":"failed","id":8,"text":"Didn't catch that..."}
 *
 *   Part C evaluation (session "eval" set): the glasses trace their side of the run and send it
 *   when the session ends:
 *   glasses -> phone   {"type":"eval_trace","run":"...","events":"<csv>","clock":"<csv>"}
 * </pre>
 *
 * A session starts on the phone; the glasses then show a Snap button. Each snap is a camera
 * photo the phone sends to Claude; the notes stream back as {@code notes} messages
 * ({@code start}, many {@code delta}s, then {@code done}). With {@code auto} on, the glasses
 * snap by themselves when the view settles on something that looks new; the phone reads the
 * photo's text and only asks Claude for notes when it is new material ({@code snap_result}
 * says what it decided). The glasses show all of a session's
 * notes as one page, newest snap at the bottom. {@code zoom} is the camera's digital zoom
 * (a centre crop of the sensor, one of {@link #ZOOM_LEVELS}), applied to photos and to the
 * view auto-snap watches. {@code history} carries the whole page, sent
 * when the glasses (re)connect during a session or a saved session is continued.
 *
 * <p>A voice request is a photo plus up to {@link #VOICE_MAX_MS} of speech from the glasses' mic
 * (16 kHz mono 16-bit little-endian PCM). The phone transcribes it while it streams in and sends
 * photo + words to Claude as the next note, ahead of any queued snaps.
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
    public static final String TYPE_SESSION = "session";
    public static final String TYPE_SNAP = "snap";
    public static final String TYPE_SNAP_RECEIVED = "snap_received";
    public static final String TYPE_NOTES = "notes";
    public static final String TYPE_SNAP_RESULT = "snap_result";
    public static final String TYPE_EVAL_TRACE = "eval_trace";

    public static final String TYPE_VOICE = "voice";
    public static final String VOICE_START = "start";
    public static final String VOICE_AUDIO = "audio";
    public static final String VOICE_STOP = "stop";
    public static final String VOICE_CANCEL = "cancel";
    public static final String VOICE_PARTIAL = "partial";
    public static final String VOICE_FINAL = "final";
    public static final String VOICE_FAILED = "failed";
    public static final int VOICE_SAMPLE_RATE = 16000;
    public static final int VOICE_CHUNK_MS = 100;
    public static final int VOICE_MAX_MS = 30_000;

    public static final String NOTES_START = "start";
    public static final String NOTES_DELTA = "delta";
    public static final String NOTES_DONE = "done";
    public static final String NOTES_ERROR = "error";
    public static final String NOTES_HISTORY = "history";

    /**
     * Camera zoom choices (centre crop of the glasses' 3264x2448 sensor). Up to 2x the crop
     * still has as many pixels as the 1440x1080 photo; beyond that text starts to soften.
     */
    public static final double[] ZOOM_LEVELS = {1.0, 1.5, 2.0, 2.5};
    public static final double DEFAULT_ZOOM = 2.0;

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
