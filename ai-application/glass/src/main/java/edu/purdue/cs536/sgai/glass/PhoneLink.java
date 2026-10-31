package edu.purdue.cs536.sgai.glass;

import android.content.Context;
import android.net.DhcpInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.util.Log;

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

import edu.purdue.cs536.sgai.common.Link;

/**
 * Keeps the glasses connected to the phone app: finds the phone (explicit host, then the
 * phone's UDP beacon, then the Wi-Fi gateway, which is the phone on its own hotspot), holds a
 * TCP connection with heartbeats, and reconnects whenever it drops.
 */
final class PhoneLink {
    private static final String TAG = "SGAI.PhoneLink";
    private static final int BEACON_WAIT_MS = 3000;
    private static final int CONNECT_TIMEOUT_MS = 3000;
    private static final int RETRY_DELAY_MS = 1000;

    enum Status { SEARCHING, CONNECTING, CONNECTED }

    interface Listener {
        /** Called from the link thread whenever anything shown on screen changes. */
        void onChanged();
    }

    private final Context context;
    private final String fixedHost;
    private final Listener listener;

    private volatile boolean running;
    private volatile Status status = Status.SEARCHING;
    private volatile String phoneAddress;
    private volatile String auth = Link.AUTH_SIGNED_OUT;
    private volatile String message = "";
    private volatile Socket socket;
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

    private void loop() {
        while (running) {
            setStatus(Status.SEARCHING, null);
            InetSocketAddress phone = locate();
            if (!running) break;
            if (phone == null) {
                sleep(RETRY_DELAY_MS);
                continue;
            }
            try {
                talkTo(phone);
            } catch (IOException | JSONException e) {
                if (running) Log.i(TAG, "link to " + phone + " ended: " + e.getMessage());
            } finally {
                closeSocket();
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
        s.setSoTimeout(Link.PING_INTERVAL_MS);
        OutputStream out = s.getOutputStream();
        BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));

        send(out, new JSONObject().put("type", Link.TYPE_HELLO)
                .put("device", Build.MANUFACTURER + " " + Build.MODEL)
                .put("version", Link.PROTOCOL_VERSION));
        setStatus(Status.CONNECTED, phone.getAddress().getHostAddress());

        long lastHeard = System.currentTimeMillis();
        long nextPing = 0;
        while (running) {
            long now = System.currentTimeMillis();
            if (now >= nextPing) {
                send(out, new JSONObject().put("type", Link.TYPE_PING));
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
        if (Link.TYPE_STATE.equals(msg.optString("type"))) {
            auth = msg.optString("auth", Link.AUTH_SIGNED_OUT);
            message = msg.optString("message", "");
            listener.onChanged();
        }
    }

    private static void send(OutputStream out, JSONObject msg) throws IOException {
        out.write((msg.toString() + "\n").getBytes(StandardCharsets.UTF_8));
        out.flush();
    }

    private InetSocketAddress locate() {
        if (fixedHost != null) return new InetSocketAddress(fixedHost, Link.CONTROL_PORT);
        InetSocketAddress fromBeacon = listenForBeacon();
        if (fromBeacon != null) return fromBeacon;
        InetAddress gateway = wifiGateway();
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
