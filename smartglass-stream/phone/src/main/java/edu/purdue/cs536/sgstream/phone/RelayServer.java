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

    void stop() {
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
        clients.remove(c);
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
                    default:
                        Log.w(TAG, "unknown packet type " + p.type);
                }
            }
        } catch (IOException e) {
            if (running) Log.i(TAG, "glasses " + address + " disconnected: " + e.getMessage());
        } finally {
            closeQuietly(s);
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
            } catch (IOException e) {
                closeQuietly(s);
            }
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
