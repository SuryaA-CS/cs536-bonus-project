package edu.purdue.cs536.sgstream.glass;

import android.content.Context;
import android.net.DhcpInfo;
import android.net.wifi.WifiManager;
import android.util.Log;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;

import edu.purdue.cs536.sgstream.protocol.Protocol;

/**
 * Finds the phone: an explicit host from the config wins; otherwise wait for the phone's
 * UDP beacon; otherwise try the {@link RememberedPhone remembered address} (networks without
 * broadcast between devices, e.g. PAL3.0) and the Wi-Fi gateway (the phone when the glasses are
 * on its hotspot), alternating between the two until one works.
 */
final class PhoneLocator {
    private static final String TAG = "SGS.PhoneLocator";
    private static final int BEACON_WAIT_MS = 3000;

    private final Context context;
    private final WifiManager wifi;
    private final StreamConfig config;
    /** Without a beacon: try the remembered address next (else the gateway). */
    private boolean preferRemembered = true;

    PhoneLocator(Context context, StreamConfig config) {
        this.context = context.getApplicationContext();
        this.wifi = (WifiManager) this.context.getSystemService(Context.WIFI_SERVICE);
        this.config = config;
    }

    /** Returns the phone's ingest address together with how it was found, or null. */
    Result locate() {
        if (config.host != null) {
            return new Result(new InetSocketAddress(config.host, config.port), "configured");
        }
        InetSocketAddress fromBeacon = listenForBeacon();
        if (fromBeacon != null) return new Result(fromBeacon, "beacon");
        String remembered = RememberedPhone.get(context);
        InetAddress gateway = wifiGateway();
        if (remembered != null && (preferRemembered || gateway == null)) {
            return new Result(new InetSocketAddress(remembered, config.port), "remembered");
        }
        if (gateway != null) return new Result(new InetSocketAddress(gateway, config.port), "gateway");
        return null;
    }

    /**
     * After an attempt: keep using whichever of the remembered address and the gateway reached
     * the phone; switch to the other after a failure.
     */
    void report(Result result, boolean reached) {
        if ("remembered".equals(result.source)) preferRemembered = reached;
        else if ("gateway".equals(result.source)) preferRemembered = !reached;
    }

    private InetSocketAddress listenForBeacon() {
        try (DatagramSocket socket = new DatagramSocket(null)) {
            socket.setReuseAddress(true);
            socket.setBroadcast(true);
            socket.bind(new InetSocketAddress(Protocol.DISCOVERY_PORT));
            socket.setSoTimeout(BEACON_WAIT_MS);
            byte[] buf = new byte[256];
            long deadline = System.currentTimeMillis() + BEACON_WAIT_MS;
            while (System.currentTimeMillis() < deadline) {
                DatagramPacket packet = new DatagramPacket(buf, buf.length);
                socket.receive(packet);
                int port = Protocol.parseBeacon(
                        new String(packet.getData(), 0, packet.getLength(), StandardCharsets.UTF_8));
                if (port > 0) return new InetSocketAddress(packet.getAddress(), port);
            }
        } catch (SocketTimeoutException e) {
            // No beacon heard.
        } catch (IOException e) {
            Log.w(TAG, "beacon listen failed", e);
        }
        return null;
    }

    @SuppressWarnings("deprecation") // DhcpInfo is the simplest way to read the gateway on API 28
    private InetAddress wifiGateway() {
        if (wifi == null) return null;
        DhcpInfo dhcp = wifi.getDhcpInfo();
        if (dhcp == null || dhcp.gateway == 0) return null;
        int gw = dhcp.gateway; // little-endian
        byte[] addr = {(byte) gw, (byte) (gw >> 8), (byte) (gw >> 16), (byte) (gw >> 24)};
        try {
            return InetAddress.getByAddress(addr);
        } catch (IOException e) {
            return null;
        }
    }

    static final class Result {
        final InetSocketAddress address;
        final String source;

        Result(InetSocketAddress address, String source) {
            this.address = address;
            this.source = source;
        }
    }
}
