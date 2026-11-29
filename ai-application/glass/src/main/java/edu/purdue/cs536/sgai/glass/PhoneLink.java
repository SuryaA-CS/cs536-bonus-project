package edu.purdue.cs536.sgai.glass;

import android.content.Context;
import android.net.DhcpInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.util.Base64;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import edu.purdue.cs536.sgai.common.Link;

/**
 * Keeps the glasses connected to the phone app: finds the phone (explicit host, then the
 * phone's UDP beacon, then the Wi-Fi gateway, which is the phone on its own hotspot), holds a
 * TCP connection with heartbeats, reconnects whenever it drops, and tracks the session and
 * notes state the phone pushes.
 */
final class PhoneLink {
    private static final String TAG = "SGAI.PhoneLink";
    private static final int BEACON_WAIT_MS = 3000;
    private static final int CONNECT_TIMEOUT_MS = 3000;
    private static final int RETRY_DELAY_MS = 1000;

    enum Status { SEARCHING, CONNECTING, CONNECTED }

    /** One snap's notes, as shown on the glasses' notes page. */
    static final class NotesEntry {
        final int snap;
        final String text;
        /** "streaming", "done", or an error message. */
        final String status;
        /** Voice requests: what the user asked; otherwise null. */
        final String prompt;

        NotesEntry(int snap, String text, String status, String prompt) {
            this.snap = snap;
            this.text = text;
            this.status = status;
            this.prompt = prompt;
        }
    }

    interface Listener {
        /** Called from the link thread whenever anything shown on screen changes. */
        void onChanged();
    }

    private final Context context;
    private final String fixedHost;
    private final Listener listener;
    private final Object sendLock = new Object();

    private volatile boolean running;
    private volatile Status status = Status.SEARCHING;
    private volatile String phoneAddress;
    private volatile String auth = Link.AUTH_SIGNED_OUT;
    private volatile String message = "";
    private volatile boolean sessionActive;
    private volatile String sessionTitle = "";
    private volatile boolean sessionAuto = true;
    private volatile float sessionZoom = (float) Link.DEFAULT_ZOOM;
    /** BONUS-PartD: compress photos before upload (switch on the phone, sent with the session). */
    private volatile boolean sessionCompress;
    /** BONUS-PartD: reveal streaming notes smoothly (switch on the phone, sent with the session). */
    private volatile boolean sessionSmooth;
    /** What the phone decided about the latest snap ("New slide", "Same slide, skipped"...). */
    private volatile String lastResult = "";
    private volatile int queued;
    /** Voice request state pushed by the phone: the request it's about, live words, and whether it's over. */
    private volatile int voiceId;
    private volatile String voiceText = "";
    private volatile boolean voiceEnded;
    /** Part C: the evaluation run's trace while its session is active, else null. */
    private volatile EvalTrace trace;
    /** The session's notes page, oldest snap first. Guarded by itself. */
    private final List<Entry> notes = new ArrayList<>();

    private static final class Entry {
        final int snap;
        final StringBuilder text = new StringBuilder();
        String status = "streaming";
        String prompt;

        Entry(int snap) {
            this.snap = snap;
        }
    }
    private volatile Socket socket;
    private volatile OutputStream out;
    private Thread thread;
    private WifiManager.MulticastLock multicastLock;

    /** @param fixedHost phone IP to use instead of discovery, or null */
    PhoneLink(Context context, String fixedHost, Listener listener) {
        this.context = context.getApplicationContext();
        this.fixedHost = fixedHost;
        this.listener = listener;
    }

    Status status() { return status; }

    String phoneAddress() { return phoneAddress; }

    String auth() { return auth; }

    String message() { return message; }

    boolean sessionActive() { return sessionActive; }

    String sessionTitle() { return sessionTitle; }

    /** Auto-snap switched on (on the phone's live screen). */
    boolean sessionAuto() { return sessionAuto; }

    /** Camera digital zoom chosen on the phone. */
    float sessionZoom() { return sessionZoom; }

    boolean sessionCompress() { return sessionCompress; }

    boolean sessionSmooth() { return sessionSmooth; }

    String lastResult() { return lastResult; }

    /** Snaps waiting on the phone behind the one being answered. */
    int queued() { return queued; }

    /** Records a Part C evaluation event (no-op outside an evaluation run). */
    void trace(String event, int id, int seq, String detail) {
        EvalTrace t = trace;
        if (t != null) t.event(event, id, seq, detail);
    }

    /** Same, at an earlier time {@code tMs} (glasses clock). */
    void trace(long tMs, String event, int id, int seq, String detail) {
        EvalTrace t = trace;
        if (t != null) t.event(tMs, event, id, seq, detail);
    }

    /** Evaluation: true once per snap, when its first word of notes is on screen. */
    boolean firstWordShown(int seq) {
        EvalTrace t = trace;
        return t != null && t.firstWordShown(seq);
    }

    /** The phone's live transcript of voice request {@code id} ("" if none yet). */
    String voiceText(int id) { return voiceId == id ? voiceText : ""; }

    /** The phone has finished with voice request {@code id} (sent to Claude, or failed). */
    boolean voiceEnded(int id) { return voiceId == id && voiceEnded; }

    /** Snapshot of the notes page, oldest snap first. */
    List<NotesEntry> notes() {
        synchronized (notes) {
            List<NotesEntry> out = new ArrayList<>(notes.size());
            for (Entry e : notes) out.add(new NotesEntry(e.snap, e.text.toString(), e.status, e.prompt));
            return out;
        }
    }

    void start() {
        running = true;
        WifiManager wifi = (WifiManager) context.getSystemService(Context.WIFI_SERVICE);
        if (wifi != null) {
            // Wi-Fi drivers drop broadcast packets in power save unless a multicast lock is held.
            multicastLock = wifi.createMulticastLock("sgai-discovery");
            multicastLock.acquire();
        }
        thread = new Thread(this::loop, "phone-link");
        thread.start();
    }

    void stop() {
        running = false;
        closeSocket();
        if (thread != null) thread.interrupt();
        if (multicastLock != null && multicastLock.isHeld()) multicastLock.release();
    }

    /** Sends a snapped photo to the phone. Blocking; call off the UI thread. */
    boolean sendSnap(int id, byte[] jpeg, int width, int height, boolean auto) {
        return sendSnap(id, jpeg, width, height, auto, 0);
    }

    /** @param voice the voice request this photo belongs to, or 0 */
    boolean sendSnap(int id, byte[] jpeg, int width, int height, boolean auto, int voice) {
        if (!sessionActive) return dropSnap(id);
        try {
            JSONObject msg = new JSONObject().put("type", Link.TYPE_SNAP).put("id", id).put("auto", auto)
                    .put("width", width).put("height", height)
                    .put("jpeg", Base64.encodeToString(jpeg, Base64.NO_WRAP));
            if (voice != 0) msg.put("voice", voice);
            if (!sessionActive) return dropSnap(id); // ended while the photo was being prepared
            return send(msg);
        } catch (JSONException e) {
            return false;
        }
    }

    /**
     * A photo taken as the session ended is not uploaded: the phone has no session for it, and at
     * the end of an evaluation run the phone app goes to the background, where Android stops its
     * network; an upload in flight then can't finish, and its blocked write held up the link
     * (heartbeats included) for minutes, so the glasses missed the next run.
     */
    private boolean dropSnap(int id) {
        Log.i(TAG, "snap " + id + ": not uploaded, the session has ended");
        return false;
    }

    /** Voice request messages ({@link Link#VOICE_START}, stop, cancel). Blocking. */
    boolean sendVoice(String op, int id, String reason) {
        try {
            JSONObject msg = new JSONObject().put("type", Link.TYPE_VOICE).put("op", op).put("id", id);
            if (reason != null) msg.put("reason", reason);
            if (Link.VOICE_START.equals(op)) {
                voiceId = id;
                voiceText = "";
                voiceEnded = false;
            }
            return send(msg);
        } catch (JSONException e) {
            return false;
        }
    }

    /** One chunk of a voice request's audio. Blocking. */
    boolean sendVoiceAudio(int id, byte[] pcm) {
        try {
            return send(new JSONObject().put("type", Link.TYPE_VOICE).put("op", Link.VOICE_AUDIO).put("id", id)
                    .put("pcm", Base64.encodeToString(pcm, Base64.NO_WRAP)));
        } catch (JSONException e) {
            return false;
        }
    }

    private void loop() {
        while (running) {
            setStatus(Status.SEARCHING, null);
            InetSocketAddress phone = locate();
            if (!running) break;
            if (phone == null) {
                sleep(RETRY_DELAY_MS);
                continue;
            }
            reachedPhone = false;
            try {
                talkTo(phone);
            } catch (IOException | JSONException e) {
                if (running) Log.i(TAG, "link to " + phone + " (" + lastSource + ") ended: " + e.getMessage());
            } finally {
                // Keep using whichever of the remembered address and the gateway reached the phone.
                if ("remembered".equals(lastSource)) preferRemembered = reachedPhone;
                else if ("gateway".equals(lastSource)) preferRemembered = !reachedPhone;
                closeSocket();
                out = null;
                auth = Link.AUTH_SIGNED_OUT;
                message = "";
            }
            sleep(RETRY_DELAY_MS);
        }
    }

    private void talkTo(InetSocketAddress phone) throws IOException, JSONException {
        setStatus(Status.CONNECTING, phone.getAddress().getHostAddress());
        Socket s = new Socket();
        socket = s;
        s.setTcpNoDelay(true);
        s.connect(phone, CONNECT_TIMEOUT_MS);
        reachedPhone = true;
        s.setSoTimeout(Link.PING_INTERVAL_MS);
        out = s.getOutputStream();
        BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));

        if (!send(new JSONObject().put("type", Link.TYPE_HELLO)
                .put("device", Build.MANUFACTURER + " " + Build.MODEL)
                .put("version", Link.PROTOCOL_VERSION))) {
            throw new IOException("could not send hello");
        }
        setStatus(Status.CONNECTED, phone.getAddress().getHostAddress());

        long lastHeard = System.currentTimeMillis();
        long nextPing = 0;
        while (running) {
            long now = System.currentTimeMillis();
            if (now >= nextPing) {
                if (!send(new JSONObject().put("type", Link.TYPE_PING).put("t0", now))) {
                    throw new IOException("send failed");
                }
                nextPing = now + Link.PING_INTERVAL_MS;
            }
            if (now - lastHeard > Link.LINK_TIMEOUT_MS) throw new IOException("phone stopped responding");
            String line;
            try {
                line = in.readLine();
            } catch (SocketTimeoutException e) {
                continue; // time to ping again
            }
            if (line == null) throw new IOException("phone closed the connection");
            lastHeard = System.currentTimeMillis();
            handle(new JSONObject(line));
        }
    }

    private void handle(JSONObject msg) {
        switch (msg.optString("type")) {
            case Link.TYPE_STATE:
                auth = msg.optString("auth", Link.AUTH_SIGNED_OUT);
                message = msg.optString("message", "");
                break;
            case Link.TYPE_SESSION:
                boolean active = msg.optBoolean("active");
                if (active != sessionActive || !active) clearNotes();
                sessionActive = active;
                sessionTitle = msg.optString("title", "");
                sessionAuto = msg.optBoolean("auto", true);
                sessionZoom = (float) msg.optDouble("zoom", Link.DEFAULT_ZOOM);
                sessionCompress = msg.optBoolean("compress", false);
                sessionSmooth = msg.optBoolean("smooth", false);
                if (!active) lastResult = "";
                updateTrace(active ? msg.optString("eval", "") : "");
                break;
            case Link.TYPE_SNAP_RESULT:
                lastResult = msg.optString("message", "");
                trace("snap_result", 0, msg.optInt("snap"), msg.optString("kind"));
                break;
            case Link.TYPE_SNAP_RECEIVED:
                queued = msg.optInt("queued");
                trace("snap_received", msg.optInt("id"), msg.optInt("snap"), "");
                break;
            case Link.TYPE_NOTES:
                handleNotes(msg);
                break;
            case Link.TYPE_VOICE:
                if (msg.optInt("id") != voiceId) return; // about an older request
                switch (msg.optString("op")) {
                    case Link.VOICE_PARTIAL:
                        voiceText = msg.optString("text", "");
                        break;
                    case Link.VOICE_FINAL:
                        voiceText = msg.optString("text", "");
                        voiceEnded = true;
                        trace("voice_final", voiceId, msg.optInt("snap"), "");
                        lastResult = "Asked: \u201c" + voiceText + "\u201d";
                        break;
                    case Link.VOICE_FAILED:
                        voiceEnded = true;
                        trace("voice_failed", voiceId, 0, msg.optString("text", ""));
                        lastResult = msg.optString("text", "Voice request failed");
                        break;
                    default:
                        return;
                }
                break;
            case Link.TYPE_PONG:
                EvalTrace t = trace;
                if (t != null && msg.has("t0") && msg.has("t")) {
                    t.clock(msg.optLong("t0"), msg.optLong("t"), System.currentTimeMillis());
                }
                return; // heartbeat; nothing to redraw
            default:
                Log.w(TAG, "unknown message " + msg.optString("type"));
                return;
        }
        listener.onChanged();
    }

    private void handleNotes(JSONObject msg) {
        String op = msg.optString("op");
        String text = msg.optString("text", "");
        int snap = msg.optInt("snap");
        synchronized (notes) {
            switch (op) {
                case Link.NOTES_START:
                    EvalTrace t = trace;
                    if (t != null) t.notesStarted(snap);
                    entry(snap).status = "streaming";
                    if (msg.has("prompt")) entry(snap).prompt = msg.optString("prompt");
                    queued = msg.optInt("queued", Math.max(0, queued - 1));
                    break;
                case Link.NOTES_DELTA:
                    entry(snap).text.append(text);
                    break;
                case Link.NOTES_DONE:
                    entry(snap).status = "done";
                    trace("notes_done", 0, snap, "");
                    break;
                case Link.NOTES_ERROR:
                    if (snap == 0) {
                        message = text; // not about a particular snap (e.g. no session running)
                    } else {
                        entry(snap).status = text.isEmpty() ? "error" : text;
                        trace("notes_error", 0, snap, text);
                    }
                    break;
                case Link.NOTES_HISTORY:
                    notes.clear();
                    JSONArray items = msg.optJSONArray("items");
                    for (int i = 0; items != null && i < items.length(); i++) {
                        JSONObject item = items.optJSONObject(i);
                        if (item == null) continue;
                        Entry e = entry(item.optInt("snap"));
                        e.text.append(item.optString("text", ""));
                        e.status = item.optString("status", "done");
                        if (item.has("prompt")) e.prompt = item.optString("prompt");
                    }
                    break;
                default:
                    Log.w(TAG, "unknown notes op " + op);
            }
        }
    }

    /**
     * Part C: starts tracing when a session for evaluation run {@code run} begins, and sends the
     * trace to the phone when it ends (or another run's session begins). Link thread.
     */
    private void updateTrace(String run) {
        EvalTrace t = trace;
        if (t != null && !t.run.equals(run)) {
            trace = null;
            t.event("trace_stop", 0, 0, "");
            try {
                boolean sent = send(t.toMessage());
                Log.i(TAG, "evaluation trace for " + t.run + (sent ? " sent" : " NOT sent (link down)"));
            } catch (JSONException e) {
                Log.e(TAG, "evaluation trace not sent", e);
            }
        }
        if (!run.isEmpty() && trace == null) {
            trace = new EvalTrace(run);
            trace.event("trace_start", 0, 0, run);
            Log.i(TAG, "evaluation run " + run + ": tracing");
        }
    }

    /** The entry for a snap, appended at the bottom of the page if it's new. Hold the lock. */
    private Entry entry(int snap) {
        for (int i = notes.size() - 1; i >= 0; i--) {
            if (notes.get(i).snap == snap) return notes.get(i);
        }
        Entry e = new Entry(snap);
        notes.add(e);
        return e;
    }

    private void clearNotes() {
        synchronized (notes) {
            notes.clear();
        }
        queued = 0;
    }

    /** Writes one JSON line; safe from any thread (the link thread pings, the camera thread snaps). */
    private boolean send(JSONObject msg) {
        OutputStream o = out;
        if (o == null) return false;
        byte[] bytes = (msg.toString() + "\n").getBytes(StandardCharsets.UTF_8);
        synchronized (sendLock) {
            try {
                o.write(bytes);
                o.flush();
                return true;
            } catch (IOException e) {
                closeSocket(); // the link thread notices and reconnects
                return false;
            }
        }
    }

    /** How the phone was found for the current attempt: fixed, beacon, remembered or gateway. */
    private volatile String lastSource = "";
    /** Without a beacon: try the remembered address next (else the gateway). */
    private volatile boolean preferRemembered = true;
    /** The current attempt reached the phone (TCP connected). */
    private volatile boolean reachedPhone;

    /**
     * Finds the phone: a fixed host (launch extra) wins; otherwise the phone's UDP beacon;
     * otherwise the {@link RememberedPhone remembered address} (networks without broadcast
     * between devices, e.g. PAL3.0) and the Wi-Fi gateway (the phone's hotspot), alternating
     * until one works.
     */
    private InetSocketAddress locate() {
        if (fixedHost != null) {
            lastSource = "fixed";
            return new InetSocketAddress(fixedHost, Link.CONTROL_PORT);
        }
        InetSocketAddress fromBeacon = listenForBeacon();
        if (fromBeacon != null) {
            lastSource = "beacon";
            return fromBeacon;
        }
        String remembered = RememberedPhone.get(context);
        InetAddress gateway = wifiGateway();
        if (remembered != null && (preferRemembered || gateway == null)) {
            lastSource = "remembered";
            return new InetSocketAddress(remembered, Link.CONTROL_PORT);
        }
        lastSource = "gateway";
        return gateway == null ? null : new InetSocketAddress(gateway, Link.CONTROL_PORT);
    }

    private InetSocketAddress listenForBeacon() {
        try (DatagramSocket ds = new DatagramSocket(null)) {
            ds.setReuseAddress(true);
            ds.bind(new InetSocketAddress(Link.DISCOVERY_PORT));
            ds.setSoTimeout(BEACON_WAIT_MS);
            byte[] buf = new byte[128];
            long deadline = System.currentTimeMillis() + BEACON_WAIT_MS;
            while (running && System.currentTimeMillis() < deadline) {
                DatagramPacket p = new DatagramPacket(buf, buf.length);
                ds.receive(p);
                int port = Link.parseBeacon(new String(p.getData(), 0, p.getLength(), StandardCharsets.UTF_8));
                if (port > 0) return new InetSocketAddress(p.getAddress(), port);
            }
        } catch (SocketTimeoutException e) {
            // No beacon heard; fall back to the gateway.
        } catch (IOException e) {
            Log.w(TAG, "beacon listen failed", e);
        }
        return null;
    }

    @SuppressWarnings("deprecation") // DhcpInfo is the simplest gateway lookup on API 28
    private InetAddress wifiGateway() {
        WifiManager wifi = (WifiManager) context.getSystemService(Context.WIFI_SERVICE);
        DhcpInfo dhcp = wifi == null ? null : wifi.getDhcpInfo();
        if (dhcp == null || dhcp.gateway == 0) return null;
        int gw = dhcp.gateway; // little-endian
        try {
            return InetAddress.getByAddress(new byte[] {(byte) gw, (byte) (gw >> 8), (byte) (gw >> 16), (byte) (gw >> 24)});
        } catch (IOException e) {
            return null;
        }
    }

    private void setStatus(Status s, String address) {
        status = s;
        phoneAddress = address;
        listener.onChanged();
    }

    private void closeSocket() {
        Socket s = socket;
        if (s == null) return;
        try {
            s.close();
        } catch (IOException ignored) {
        }
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignored) {
            // stop() interrupts; the loop condition handles it.
        }
    }
}
