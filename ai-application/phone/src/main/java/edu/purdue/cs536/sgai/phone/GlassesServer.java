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
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import edu.purdue.cs536.sgai.common.Link;

/**
 * Accepts the glasses app on {@link Link#CONTROL_PORT}, announces itself with a UDP beacon on
 * every network the phone is on (hotspot, Wi-Fi), answers heartbeats, and pushes the current
 * sign-in state to the glasses. One pair of glasses at a time; the newest connection wins.
 */
final class GlassesServer {
    private static final String TAG = "SGAI.GlassesServer";

    interface Listener {
        /** Glasses connected ({@code device} non-null) or disconnected (both null). Background thread. */
        void onGlassesChanged(String device, String address);
    }

    private final Listener listener;
    /** All writes to the glasses go through here, so callers (incl. the UI thread) never block. */
    private final ExecutorService writer = Executors.newSingleThreadExecutor(r -> daemon(r, "glasses-writer"));

    private volatile boolean running;
    private volatile ServerSocket server;
    private volatile Socket glasses;
    private volatile JSONObject state = stateMessage(Link.AUTH_SIGNED_OUT, "");

    GlassesServer(Listener listener) {
        this.listener = listener;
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

    /** Sets the sign-in state shown on the glasses; sent now and to every future connection. */
    void setState(String auth, String message) {
        state = stateMessage(auth, message);
        Socket s = glasses;
        if (s != null) send(s, state);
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
                        listener.onGlassesChanged(device, address);
                        send(s, state);
                        break;
                    case Link.TYPE_PING:
                        send(s, new JSONObject().put("type", Link.TYPE_PONG));
                        break;
                    default:
                        Log.w(TAG, "unknown message " + line);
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
