package edu.purdue.cs536.sgstream.phone;

import android.util.Log;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;

import edu.purdue.cs536.sgstream.protocol.Packet;
import edu.purdue.cs536.sgstream.protocol.Protocol;
import edu.purdue.cs536.sgstream.protocol.RateMeter;
import edu.purdue.cs536.sgstream.protocol.StreamInfo;
import edu.purdue.cs536.sgstream.protocol.TraceLog;

/**
 * Accepts the glasses' stream on {@link Protocol#GLASS_INGEST_PORT}, hands frames to the
 * on-screen decoder, and relays them unchanged (no re-encoding) to laptop clients on
 * {@link Protocol#LAPTOP_RAW_PORT} and {@link Protocol#LAPTOP_FRAMED_PORT}.
 */
final class RelayServer {
    private static final String TAG = "SGS.RelayServer";

    interface Listener {
        void onStreamInfo(StreamInfo info);

        void onConfig(byte[] csd);

        void onFrame(Packet frame);

        void onGlassesChanged(String address);
    }

    private final Listener listener;
    private final List<ClientSession> clients = new CopyOnWriteArrayList<>();
    private final List<ServerSocket> servers = new CopyOnWriteArrayList<>();
    private final RateMeter ingestMeter = new RateMeter();
    private final AtomicLong framesIn = new AtomicLong();
    private final AtomicLong seqGaps = new AtomicLong();
    /** Socket writes requested from other threads (incl. the UI thread) happen here. */
    private final ExecutorService control = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "control");
        t.setDaemon(true);
        return t;
    });

    private volatile boolean running;
    private volatile Socket glassSocket;
    private volatile String glassAddress;
    private volatile Packet hello;
    private volatile Packet config;
    private volatile StreamInfo streamInfo;
    /** Part C experiment traces; null when not tracing. */
    private volatile TraceLog frameLog;
    private volatile TraceLog eventLog;
    private volatile TraceLog downlinkLog;
    private volatile TraceLog displayLog;
    /** The trace being written (dir and label), or null; the glasses' files land here too. */
    private volatile java.io.File traceDir;
    private volatile String traceLabel;
    /** BONUS-PartD sender options for the glasses (switches on the phone). */
    private volatile boolean adaptiveBitrate;
    private volatile boolean ageDrops;
    /** Counted down when the glasses have sent their trace files (TRACE_DONE). */
    private volatile java.util.concurrent.CountDownLatch glassesTraceDone;

    RelayServer(Listener listener) {
        this.listener = listener;
    }

    void start() throws IOException {
        running = true;
        ServerSocket ingest = listen(Protocol.GLASS_INGEST_PORT);
        ServerSocket raw = listen(Protocol.LAPTOP_RAW_PORT);
        ServerSocket framed = listen(Protocol.LAPTOP_FRAMED_PORT);
        startThread("ingest-accept", () -> acceptGlasses(ingest));
        startThread("raw-accept", () -> acceptClients(raw, false));
        startThread("framed-accept", () -> acceptClients(framed, true));
        startThread("beacon", this::beaconLoop);
        startThread("heartbeat", this::heartbeatLoop);
    }

    /**
     * Starts writing experiment traces to {@code dir}: phone_frames.csv (one row per frame from
     * the glasses: the uplink), phone_downlink.csv (every control message sent to the glasses:
     * the downlink), phone_display.csv (every frame shown on screen, written by the decoder via
     * {@link #displayLog()}) and phone_events.csv (connections, disconnections, stream changes).
     * The glasses are asked to trace too (now, and whenever they connect); their files come back
     * into {@code dir} when the trace is stopped with {@link #stopTraceWithGlasses}.
     */
    synchronized void startTrace(java.io.File dir, String label) throws IOException {
        stopTrace();
        traceDir = dir;
        traceLabel = label;
        frameLog = TraceLog.create(dir, "phone_frames.csv",
                "recv_wall_us,seq,keyframe,bytes,pts_us,capture_wall_us,clock_synced,capture_to_phone_ms");
        eventLog = TraceLog.create(dir, "phone_events.csv", "wall_us,event,detail");
        downlinkLog = TraceLog.create(dir, "phone_downlink.csv", "send_wall_us,type,bytes");
        displayLog = TraceLog.create(dir, "phone_display.csv",
                "shown_wall_us,seq,pts_us,capture_wall_us,clock_synced,capture_to_display_ms");
        eventLog.event("trace_start", label);
        eventLog.event("options", optionsText());
        String glasses = glassAddress;
        if (glasses != null) {
            eventLog.event("glasses_already_connected", glasses);
            control.execute(() -> sendTraceStart(label));
        }
    }

    /**
     * Stops tracing after asking the glasses for their trace files (waiting up to
     * {@code timeoutMs} for them), then runs {@code done} on a background thread.
     */
    void stopTraceWithGlasses(long timeoutMs, Runnable done) {
        java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(1);
        boolean ask = traceLabel != null && glassSocket != null;
        if (ask) {
            glassesTraceDone = latch;
            control.execute(() -> sendControl(Protocol.CTRL_TRACE_STOP));
        }
        startThread("trace-stop", () -> {
            boolean got = false;
            if (ask) {
                try {
                    got = latch.await(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS);
                } catch (InterruptedException ignored) {
                }
            }
            traceEvent(got ? "glasses_trace_received" : "glasses_trace_missing", ask ? "" : "glasses not connected");
            stopTrace();
            done.run();
        });
    }

    synchronized void stopTrace() {
        TraceLog e = eventLog;
        if (e != null) e.event("trace_stop", "");
        TraceLog d = displayLog;
        displayLog = null; // the decoder stops writing first
        if (frameLog != null) frameLog.close();
        if (downlinkLog != null) downlinkLog.close();
        if (d != null) d.close();
        if (e != null) e.close();
        frameLog = null;
        downlinkLog = null;
        eventLog = null;
        traceLabel = null;
    }

    /** Where the decoder logs frames shown on screen while tracing, else null. */
    TraceLog displayLog() {
        return displayLog;
    }

    private void traceSent(int type, int bytes) {
        TraceLog d = downlinkLog;
        if (d != null) d.row(System.currentTimeMillis() * 1000, String.valueOf((char) type), bytes);
    }

    private void traceEvent(String event, String detail) {
        TraceLog e = eventLog;
        if (e != null) e.event(event, detail);
    }

    void stop() {
        stopTrace();
        running = false;
        for (ServerSocket s : servers) closeQuietly(s);
        closeQuietly(glassSocket);
        for (ClientSession c : clients) c.close();
        clients.clear();
        control.shutdownNow();
    }

    // ---- state for the UI and for clients ----

    Packet hello() { return hello; }

    Packet config() { return config; }

    StreamInfo streamInfo() { return streamInfo; }

    String glassAddress() { return glassAddress; }

    int clientCount() { return clients.size(); }

    long framesIn() { return framesIn.get(); }

    long seqGaps() { return seqGaps.get(); }

    RateMeter.Rate sampleIngest() { return ingestMeter.sample(); }

    void removeClient(ClientSession c) {
        if (clients.remove(c)) traceEvent("laptop_disconnected", c.describe());
    }

    /**
     * Asks the glasses for a key frame so a newly started viewer can begin decoding at once.
     * Safe to call from any thread, including the UI thread (the write happens in background).
     */
    void requestKeyFrame() {
        if (running) control.execute(() -> sendControl(Protocol.CTRL_REQUEST_KEYFRAME));
    }

    // ---- glasses side ----

    private void acceptGlasses(ServerSocket server) {
        while (running) {
            try {
                Socket s = server.accept();
                s.setTcpNoDelay(true);
                // Only one pair of glasses at a time: the newest connection wins.
                closeQuietly(glassSocket);
                glassSocket = s;
                startThread("ingest", () -> readGlasses(s));
            } catch (IOException e) {
                if (running) Log.w(TAG, "ingest accept", e);
            }
        }
    }

    private void readGlasses(Socket s) {
        String address = s.getInetAddress().getHostAddress();
        glassAddress = address;
        listener.onGlassesChanged(address);
        Log.i(TAG, "glasses connected from " + address);
        traceEvent("glasses_connected", address);
        String tracing = traceLabel;
        if (tracing != null) control.execute(() -> sendTraceStart(tracing)); // (re)connected mid-run
        control.execute(this::sendOptions); // BONUS-PartD: the glasses start with both options off
        String endReason = "closed";
        int lastSeq = -1;
        try {
            DataInputStream in = new DataInputStream(new BufferedInputStream(s.getInputStream(), 256 * 1024));
            Protocol.readMagic(in);
            while (running) {
                Packet p = Packet.readFrom(in);
                switch (p.type) {
                    case Protocol.TYPE_HELLO:
                        hello = p;
                        streamInfo = StreamInfo.fromHello(p);
                        Log.i(TAG, "stream " + streamInfo);
                        traceEvent("stream_info", streamInfo.toString());
                        listener.onStreamInfo(streamInfo);
                        for (ClientSession c : clients) c.offer(p);
                        break;
                    case Protocol.TYPE_CONFIG:
                        config = p;
                        listener.onConfig(p.payload);
                        for (ClientSession c : clients) c.offer(p);
                        break;
                    case Protocol.TYPE_PING:
                        sendPong(p.wallClockUs, System.currentTimeMillis() * 1000);
                        break;
                    case Protocol.TYPE_FRAME:
                        TraceLog fl = frameLog;
                        if (fl != null) {
                            long now = System.currentTimeMillis() * 1000;
                            fl.row(now, p.seq, p.isKeyFrame() ? 1 : 0, p.payload.length, p.ptsUs, p.wallClockUs,
                                    p.isClockSynced() ? 1 : 0,
                                    p.isClockSynced() ? String.format(java.util.Locale.US, "%.1f",
                                            (now - p.wallClockUs) / 1000.0) : "");
                        }
                        framesIn.incrementAndGet();
                        if (lastSeq >= 0 && p.seq > lastSeq + 1) seqGaps.addAndGet(p.seq - lastSeq - 1);
                        lastSeq = p.seq;
                        if (p.isClockSynced()) {
                            ingestMeter.add(p.payload.length,
                                    (System.currentTimeMillis() * 1000 - p.wallClockUs) / 1000.0);
                        } else {
                            ingestMeter.add(p.payload.length);
                        }
                        listener.onFrame(p);
                        for (ClientSession c : clients) c.offer(p);
                        break;
                    case Protocol.TYPE_TRACE_FILE:
                        saveGlassesTraceFile(p.payload);
                        break;
                    case Protocol.TYPE_TRACE_DONE:
                        java.util.concurrent.CountDownLatch done = glassesTraceDone;
                        if (done != null) done.countDown();
                        break;
                    default:
                        Log.w(TAG, "unknown packet type " + p.type);
                }
            }
        } catch (IOException e) {
            if (running) Log.i(TAG, "glasses " + address + " disconnected: " + e.getMessage());
            endReason = String.valueOf(e.getMessage());
        } finally {
            closeQuietly(s);
            traceEvent("glasses_disconnected", address + ": " + endReason);
            if (glassSocket == s) {
                glassSocket = null;
                glassAddress = null;
                listener.onGlassesChanged(null);
            }
        }
    }

    private void heartbeatLoop() {
        while (running) {
            sendControl(Protocol.CTRL_HEARTBEAT);
            sleep(Protocol.HEARTBEAT_INTERVAL_MS);
        }
    }

    private void sendControl(int b) {
        Socket s = glassSocket;
        if (s == null) return;
        synchronized (this) {
            try {
                OutputStream out = s.getOutputStream();
                out.write(b);
                out.flush();
                traceSent(b, 1);
            } catch (IOException e) {
                closeQuietly(s);
            }
        }
    }

    // ---- BONUS-PartD: Adaptive Bitrate / Age-Based Drops switches ----

    /** Sets the glasses' sender options; sent now if they're connected, else when they connect. */
    void setOptions(boolean adaptiveBitrate, boolean ageDrops) {
        this.adaptiveBitrate = adaptiveBitrate;
        this.ageDrops = ageDrops;
        traceEvent("options", optionsText());
        if (running) control.execute(this::sendOptions);
    }

    String optionsText() {
        return "adaptive_bitrate=" + (adaptiveBitrate ? "on" : "off") + " age_drops=" + (ageDrops ? "on" : "off");
    }

    private void sendOptions() {
        Socket s = glassSocket;
        if (s == null) return;
        byte[] msg = Protocol.encodeOptions(adaptiveBitrate, ageDrops);
        synchronized (this) {
            try {
                OutputStream out = s.getOutputStream();
                out.write(msg);
                out.flush();
                traceSent(Protocol.CTRL_OPTIONS, msg.length);
            } catch (IOException e) {
                closeQuietly(s);
            }
        }
    }

    private void sendTraceStart(String label) {
        Socket s = glassSocket;
        if (s == null || label == null) return;
        byte[] msg = Protocol.encodeTraceStart(label);
        synchronized (this) {
            try {
                OutputStream out = s.getOutputStream();
                out.write(msg);
                out.flush();
                traceSent(Protocol.CTRL_TRACE_START, msg.length);
            } catch (IOException e) {
                closeQuietly(s);
            }
        }
    }

    /** A trace file from the glasses, saved next to the phone's own trace files. */
    private void saveGlassesTraceFile(byte[] payload) {
        java.io.File dir = traceDir;
        int nl = -1;
        for (int i = 0; i < payload.length; i++) {
            if (payload[i] == '\n') {
                nl = i;
                break;
            }
        }
        if (dir == null || nl <= 0) return;
        String name = new String(payload, 0, nl, java.nio.charset.StandardCharsets.UTF_8);
        if (!name.matches("[A-Za-z0-9._-]+")) return; // a plain file name, nothing else
        try (java.io.FileOutputStream out = new java.io.FileOutputStream(new java.io.File(dir, name))) {
            out.write(payload, nl + 1, payload.length - nl - 1);
            Log.i(TAG, "glasses trace file " + name + " (" + (payload.length - nl - 1) + " bytes)");
        } catch (IOException e) {
            Log.w(TAG, "could not save glasses trace file " + name, e);
        }
    }

    private void sendPong(long glassSendUs, long phoneRecvUs) {
        Socket s = glassSocket;
        if (s == null) return;
        synchronized (this) {
            try {
                // One write so the 17-byte message is never interleaved with other control bytes.
                java.io.ByteArrayOutputStream msg = new java.io.ByteArrayOutputStream(17);
                DataOutputStream d = new DataOutputStream(msg);
                d.writeByte(Protocol.CTRL_PONG);
                d.writeLong(glassSendUs);
                d.writeLong(phoneRecvUs);
                OutputStream out = s.getOutputStream();
                out.write(msg.toByteArray());
                out.flush();
                traceSent(Protocol.CTRL_PONG, msg.size());
            } catch (IOException e) {
                closeQuietly(s);
            }
        }
    }

    // ---- laptop side ----

    private void acceptClients(ServerSocket server, boolean framed) {
        while (running) {
            try {
                Socket s = server.accept();
                s.setTcpNoDelay(true);
                ClientSession c = new ClientSession(s, framed, this);
                clients.add(c);
                c.start();
                Log.i(TAG, (framed ? "framed" : "raw") + " client " + s.getInetAddress().getHostAddress());
                traceEvent("laptop_connected", c.describe());
                requestKeyFrame();
            } catch (IOException e) {
                if (running) Log.w(TAG, "client accept", e);
            }
        }
    }

    // ---- discovery ----

    /** Broadcasts a beacon on every IPv4 interface (hotspot, Wi-Fi, ...) once per second. */
    private void beaconLoop() {
        byte[] msg = Protocol.beacon(Protocol.GLASS_INGEST_PORT).getBytes(StandardCharsets.UTF_8);
        try (DatagramSocket socket = new DatagramSocket()) {
            socket.setBroadcast(true);
            while (running) {
                for (InetAddress bcast : broadcastAddresses()) {
                    try {
                        socket.send(new DatagramPacket(msg, msg.length, bcast, Protocol.DISCOVERY_PORT));
                    } catch (IOException ignored) {
                        // Interface may have gone away; try again next round.
                    }
                }
                sleep(1000);
            }
        } catch (IOException e) {
            Log.w(TAG, "beacon disabled", e);
        }
    }

    private static List<InetAddress> broadcastAddresses() {
        List<InetAddress> result = new ArrayList<>();
        try {
            for (NetworkInterface nif : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!nif.isUp() || nif.isLoopback()) continue;
                for (InterfaceAddress a : nif.getInterfaceAddresses()) {
                    if (a.getBroadcast() != null) result.add(a.getBroadcast());
                }
            }
        } catch (IOException ignored) {
        }
        return result;
    }

    /** "name ip" for each IPv4 interface, so the user knows which address to give the laptop. */
    static List<String> localAddresses() {
        List<String> result = new ArrayList<>();
        try {
            for (NetworkInterface nif : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!nif.isUp() || nif.isLoopback()) continue;
                for (InterfaceAddress a : nif.getInterfaceAddresses()) {
                    if (a.getBroadcast() != null) {
                        result.add(nif.getName() + " " + a.getAddress().getHostAddress());
                    }
                }
            }
        } catch (IOException ignored) {
        }
        return result;
    }

    // ---- helpers ----

    private ServerSocket listen(int port) throws IOException {
        ServerSocket s = new ServerSocket();
        s.setReuseAddress(true);
        s.bind(new java.net.InetSocketAddress(port));
        servers.add(s);
        return s;
    }

    private static void startThread(String name, Runnable r) {
        Thread t = new Thread(r, name);
        t.setDaemon(true);
        t.start();
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignored) {
        }
    }

    static void closeQuietly(java.io.Closeable c) {
        if (c == null) return;
        try {
            c.close();
        } catch (IOException ignored) {
        }
    }
}
