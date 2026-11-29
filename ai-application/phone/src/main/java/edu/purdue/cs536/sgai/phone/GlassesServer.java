package edu.purdue.cs536.sgai.phone;

import android.util.Log;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import edu.purdue.cs536.sgai.common.Link;

/**
 * Accepts the glasses app on {@link Link#CONTROL_PORT}, announces itself with a UDP beacon on
 * every network the phone is on (hotspot, Wi-Fi), answers heartbeats, and exchanges messages
 * with the glasses. "Sticky" messages (connection state, session, latest notes) are replayed
 * whenever the glasses (re)connect. One pair of glasses at a time; the newest connection wins.
 */
final class GlassesServer {
    private static final String TAG = "SGAI.GlassesServer";

    interface Listener {
        /** Glasses connected ({@code device} non-null) or disconnected (both null). Background thread. */
        void onGlassesChanged(String device, String address);

        /** Any other message from the glasses (e.g. a snap). Background thread. */
        void onGlassesMessage(JSONObject msg);
    }

    private final Listener listener;
    /** All writes to the glasses go through here, so callers (incl. the UI thread) never block. */
    private final ExecutorService writer = Executors.newSingleThreadExecutor(r -> daemon(r, "glasses-writer"));

    private volatile boolean running;
    private volatile ServerSocket server;
    private volatile Socket glasses;
    /** Replayed to the glasses on every connection, in insertion order. */
    private final Map<String, JSONObject> sticky = new LinkedHashMap<>();

    GlassesServer(Listener listener) {
        this.listener = listener;
        setSticky(Link.TYPE_STATE, stateMessage(Link.AUTH_SIGNED_OUT, ""));
    }

    void start() throws IOException {
        running = true;
        ServerSocket s = new ServerSocket();
        s.setReuseAddress(true);
        s.bind(new InetSocketAddress(Link.CONTROL_PORT));
        server = s;
        daemon(this::acceptLoop, "glasses-accept").start();
        daemon(this::beaconLoop, "beacon").start();
    }

    void stop() {
        running = false;
        closeQuietly(server);
        closeQuietly(glasses);
        writer.shutdownNow();
    }

    /** Sets the connection state shown on the glasses; sent now and on every future connection. */
    void setState(String auth, String message) {
        setSticky(Link.TYPE_STATE, stateMessage(auth, message));
        send(sticky(Link.TYPE_STATE));
    }

    /** Remembers {@code msg} under {@code key} to replay on reconnect (null removes it). Doesn't send. */
    void setSticky(String key, JSONObject msg) {
        synchronized (sticky) {
            if (msg == null) sticky.remove(key);
            else sticky.put(key, msg);
        }
    }

    private JSONObject sticky(String key) {
        synchronized (sticky) {
            return sticky.get(key);
        }
    }

    boolean isConnected() {
        return glasses != null;
    }

    /** Sends a message to the connected glasses, if any. Never blocks. */
    void send(JSONObject msg) {
        Socket s = glasses;
        if (s != null && msg != null) send(s, msg);
    }

    private void acceptLoop() {
        while (running) {
            try {
                Socket s = server.accept();
                s.setTcpNoDelay(true);
                s.setSoTimeout(Link.LINK_TIMEOUT_MS);
                closeQuietly(glasses);
                glasses = s;
                daemon(() -> serve(s), "glasses-reader").start();
            } catch (IOException e) {
                if (running) Log.w(TAG, "accept failed", e);
            }
        }
    }

    private void serve(Socket s) {
        String address = s.getInetAddress().getHostAddress();
        boolean announced = false;
        try {
            BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
            String line;
            while (running && (line = in.readLine()) != null) {
                JSONObject msg = new JSONObject(line);
                switch (msg.optString("type")) {
                    case Link.TYPE_HELLO:
                        String device = msg.optString("device", "glasses");
                        Log.i(TAG, "glasses connected: " + device + " at " + address);
                        announced = true;
                        List<JSONObject> replay;
                        synchronized (sticky) {
                            replay = new ArrayList<>(sticky.values());
                        }
                        for (JSONObject m : replay) send(s, m);
                        listener.onGlassesChanged(device, address);
                        break;
                    case Link.TYPE_PING:
                        // t: this phone's clock, for the glasses' clock sync (Part C evaluation).
                        send(s, new JSONObject().put("type", Link.TYPE_PONG).put("t0", msg.optLong("t0"))
                                .put("t", System.currentTimeMillis()));
                        break;
                    default:
                        listener.onGlassesMessage(msg);
                }
            }
        } catch (IOException | JSONException e) {
            if (running) Log.i(TAG, "glasses " + address + " disconnected: " + e.getMessage());
        } finally {
            closeQuietly(s);
            if (glasses == s) {
                glasses = null;
                if (announced) listener.onGlassesChanged(null, null);
            }
        }
    }

    private void send(Socket s, JSONObject msg) {
        byte[] bytes = (msg.toString() + "\n").getBytes(StandardCharsets.UTF_8);
        try {
            writer.execute(() -> {
                try {
                    OutputStream out = s.getOutputStream();
                    out.write(bytes);
                    out.flush();
                } catch (IOException e) {
                    closeQuietly(s); // the reader notices and reports the disconnect
                }
            });
        } catch (java.util.concurrent.RejectedExecutionException ignored) {
            // Shutting down.
        }
    }

    private void beaconLoop() {
        byte[] msg = Link.beacon(Link.CONTROL_PORT).getBytes(StandardCharsets.UTF_8);
        try (DatagramSocket ds = new DatagramSocket()) {
            ds.setBroadcast(true);
            while (running) {
                for (InetAddress bcast : broadcastAddresses()) {
                    try {
                        ds.send(new DatagramPacket(msg, msg.length, bcast, Link.DISCOVERY_PORT));
                    } catch (IOException ignored) {
                        // Interface went away; retry next round.
                    }
                }
                Thread.sleep(Link.BEACON_INTERVAL_MS);
            }
        } catch (IOException | InterruptedException e) {
            if (running) Log.w(TAG, "beacon stopped", e);
        }
    }

    private static List<InetAddress> broadcastAddresses() {
        List<InetAddress> result = new ArrayList<>();
        for (InterfaceAddress a : interfaceAddresses()) result.add(a.getBroadcast());
        return result;
    }

    /** IPv4 addresses of the phone on local networks (hotspot, Wi-Fi), for display. */
    static List<String> localAddresses() {
        List<String> result = new ArrayList<>();
        for (InterfaceAddress a : interfaceAddresses()) result.add(a.getAddress().getHostAddress());
        return result;
    }

    private static List<InterfaceAddress> interfaceAddresses() {
        List<InterfaceAddress> result = new ArrayList<>();
        try {
            for (NetworkInterface nif : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!nif.isUp() || nif.isLoopback()) continue;
                for (InterfaceAddress a : nif.getInterfaceAddresses()) {
                    // Only broadcast-capable (LAN) interfaces; skips cellular and VPN tunnels.
                    if (a.getBroadcast() != null) result.add(a);
                }
            }
        } catch (IOException ignored) {
        }
        return result;
    }

    private static JSONObject stateMessage(String auth, String message) {
        try {
            return new JSONObject().put("type", Link.TYPE_STATE).put("auth", auth).put("message", message);
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    private static Thread daemon(Runnable r, String name) {
        Thread t = new Thread(r, name);
        t.setDaemon(true);
        return t;
    }

    private static void closeQuietly(Closeable c) {
        if (c == null) return;
        try {
            c.close();
        } catch (IOException ignored) {
        }
    }
}
