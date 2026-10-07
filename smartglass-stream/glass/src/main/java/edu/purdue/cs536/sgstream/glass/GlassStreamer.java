package edu.purdue.cs536.sgstream.glass;

import android.content.Context;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.util.Log;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import edu.purdue.cs536.sgstream.protocol.ClockSync;
import edu.purdue.cs536.sgstream.protocol.Packet;
import edu.purdue.cs536.sgstream.protocol.Protocol;
import edu.purdue.cs536.sgstream.protocol.RateMeter;
import edu.purdue.cs536.sgstream.protocol.StreamInfo;

/**
 * Runs the camera/encoder and keeps a TCP connection to the phone, reconnecting as needed.
 *
 * <p>Encoded frames go through a bounded queue. If the network cannot keep up and the queue
 * fills, frames are dropped until the next key frame (and one is requested immediately), so
 * the receiver never sees a frame that references a dropped one.
 */
final class GlassStreamer implements CameraEncoder.Sink {
    private static final String TAG = "SGS.GlassStreamer";
    private static final int QUEUE_CAPACITY = 45; // ~1.5 s at 30 fps
    private static final int CONNECT_TIMEOUT_MS = 3000;
    private static final int RETRY_DELAY_MS = 1000;

    interface Listener {
        /** Called from background threads when something worth showing happens. */
        void onStateChanged(String state);
    }

    private final Context context;
    private final StreamConfig config;
    private final Listener listener;
    private final CameraEncoder encoder;
    private final ArrayBlockingQueue<Packet> queue = new ArrayBlockingQueue<>(QUEUE_CAPACITY);
    private final RateMeter sentMeter = new RateMeter();
    private final AtomicInteger seq = new AtomicInteger();
    private final AtomicLong droppedFrames = new AtomicLong();
    private final ClockSync clock = new ClockSync();

    private volatile boolean running;
    private volatile boolean connected;
    private volatile boolean waitingForKeyFrame = true;
    private volatile Packet latestConfig;
    private volatile Socket socket;
    private volatile String state = "starting";
    private volatile String target = "-";
    private Thread networkThread;
    private WifiManager.WifiLock wifiLock;
    private WifiManager.MulticastLock multicastLock;

    GlassStreamer(Context context, StreamConfig config, Listener listener) {
        this.context = context.getApplicationContext();
        this.config = config;
        this.listener = listener;
        this.encoder = new CameraEncoder(context, config, this);
    }

    void start() throws Exception {
        running = true;
        acquireWifiLocks();
        encoder.start();
        networkThread = new Thread(this::networkLoop, "glass-network");
        networkThread.start();
    }

    void stop() {
        running = false;
        closeSocket();
        if (networkThread != null) networkThread.interrupt();
        encoder.stop();
        releaseWifiLocks();
    }

    String state() { return state; }

    String target() { return target; }

    String resolution() {
        return encoder.width() + "x" + encoder.height() + "@" + encoder.fps() + " cam" + encoder.cameraId();
    }

    long droppedFrames() { return droppedFrames.get(); }

    long skippedCaptures() { return encoder.skippedCaptures(); }

    RateMeter.Rate sampleSent() { return sentMeter.sample(); }

    /** Round-trip time to the phone from the last ping, or -1. */
    long rttMs() {
        long rtt = clock.lastRttUs();
        return rtt < 0 ? -1 : rtt / 1000;
    }

    boolean clockSynced() { return clock.isSynced(); }

    // ---- CameraEncoder.Sink (called on the camera thread) ----

    @Override
    public void onCodecConfig(byte[] csd, long ptsUs) {
        byte[] repaired = Protocol.repairCodecConfig(csd);
        if (repaired != csd) Log.w(TAG, "encoder emitted a corrupt PPS; substituted the standard Baseline PPS");
        Packet packet = Packet.config(repaired, ptsUs);
        latestConfig = packet;
        if (connected && !queue.offer(packet)) {
            queue.clear();
            waitingForKeyFrame = true;
            queue.offer(packet);
        }
    }

    @Override
    public void onFrame(byte[] data, long ptsUs, long captureWallClockUs, boolean keyFrame) {
        // Stamp the capture time in the phone's clock once the clocks are synced.
        int flags = (keyFrame ? Protocol.FLAG_KEYFRAME : 0)
                | (clock.isSynced() ? Protocol.FLAG_CLOCK_SYNCED : 0);
        Packet packet = new Packet(Protocol.TYPE_FRAME, flags, seq.incrementAndGet(), ptsUs,
                captureWallClockUs + clock.offsetUs(), data);
        if (!connected) return;
        if (waitingForKeyFrame) {
            if (!keyFrame) {
                droppedFrames.incrementAndGet();
                return;
            }
            waitingForKeyFrame = false;
        }
        if (!queue.offer(packet)) {
            // Network is behind: flush and resynchronise on the next key frame.
            droppedFrames.addAndGet(queue.size() + 1);
            queue.clear();
            waitingForKeyFrame = true;
            encoder.requestKeyFrame();
        }
    }

    @Override
    public void onError(String message, Throwable t) {
        Log.e(TAG, message, t);
        setState("ERROR: " + message);
    }

    // ---- network ----

    private void networkLoop() {
        PhoneLocator locator = new PhoneLocator(context, config);
        while (running) {
            setState("looking for phone");
            PhoneLocator.Result found = locator.locate();
            if (!running) break;
            if (found == null) {
                setState("no phone found (not on Wi-Fi?)");
                sleep(RETRY_DELAY_MS);
                continue;
            }
            target = found.address.getAddress().getHostAddress() + ":" + found.address.getPort()
                    + " (" + found.source + ")";
            try {
                streamTo(found.address);
            } catch (IOException e) {
                if (running) Log.w(TAG, "connection to " + target + " ended", e);
                if (running) setState("disconnected: " + e.getMessage());
            } finally {
                connected = false;
                closeSocket();
            }
            sleep(RETRY_DELAY_MS);
        }
    }

    private void streamTo(InetSocketAddress address) throws IOException {
        setState("connecting");
        Socket s = new Socket();
        socket = s;
        s.setTcpNoDelay(true);
        s.connect(address, CONNECT_TIMEOUT_MS);
        s.setSoTimeout(Protocol.HEARTBEAT_TIMEOUT_MS);
        OutputStream out = new BufferedOutputStream(s.getOutputStream(), 64 * 1024);

        Protocol.writeMagic(out);
        new StreamInfo(encoder.width(), encoder.height(), encoder.fps(), config.bitrateBps,
                Build.MANUFACTURER + " " + Build.MODEL).toHello().writeTo(out);
        Packet cfg = latestConfig;
        if (cfg != null) cfg.writeTo(out);
        out.flush();

        queue.clear();
        clock.reset();
        waitingForKeyFrame = true;
        connected = true;
        encoder.requestKeyFrame();
        startControlReader(s);
        setState("streaming");

        long nextPingMs = 0;
        while (running && !s.isClosed()) {
            long nowMs = System.currentTimeMillis();
            if (nowMs >= nextPingMs) {
                Packet.ping(nowMs * 1000).writeTo(out);
                out.flush();
                nextPingMs = nowMs + Protocol.PING_INTERVAL_MS;
            }
            Packet p;
            try {
                p = queue.poll(100, TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                break;
            }
            if (p == null) continue;
            p.writeTo(out);
            if (queue.isEmpty()) out.flush();
            if (p.type == Protocol.TYPE_FRAME) sentMeter.add(p.payload.length);
        }
        if (s.isClosed() && running) throw new IOException("link lost (no heartbeat)");
    }

    /** Reads the phone's control messages; closes the socket if the heartbeat stops. */
    private void startControlReader(Socket s) {
        Thread reader = new Thread(() -> {
            try {
                DataInputStream in = new DataInputStream(new BufferedInputStream(s.getInputStream()));
                while (running) {
                    int b = in.read();
                    if (b < 0) break;
                    if (b == Protocol.CTRL_REQUEST_KEYFRAME) {
                        encoder.requestKeyFrame();
                    } else if (b == Protocol.CTRL_PONG) {
                        long t0 = in.readLong();
                        long t1 = in.readLong();
                        clock.addSample(t0, t1, System.currentTimeMillis() * 1000);
                    }
                }
            } catch (SocketTimeoutException e) {
                Log.w(TAG, "phone heartbeat timed out");
            } catch (IOException ignored) {
                // Socket closed.
            }
            try {
                s.close();
            } catch (IOException ignored) {
            }
        }, "glass-control");
        reader.setDaemon(true);
        reader.start();
    }

    private void closeSocket() {
        Socket s = socket;
        if (s != null) {
            try {
                s.close();
            } catch (IOException ignored) {
            }
        }
    }

    private void setState(String newState) {
        state = newState;
        Log.i(TAG, "state: " + newState);
        listener.onStateChanged(newState);
    }

    private void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignored) {
            // stop() interrupts us; the loop condition handles it.
        }
    }

    @SuppressWarnings("deprecation") // WIFI_MODE_FULL_HIGH_PERF is the right mode on API 28
    private void acquireWifiLocks() {
        WifiManager wifi = (WifiManager) context.getSystemService(Context.WIFI_SERVICE);
        if (wifi == null) return;
        // Keeps Wi-Fi out of power-save while streaming (power save adds ~100+ ms of latency).
        wifiLock = wifi.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "sgstream");
        wifiLock.acquire();
        // Needed to receive the phone's broadcast beacon.
        multicastLock = wifi.createMulticastLock("sgstream-discovery");
        multicastLock.acquire();
    }

    private void releaseWifiLocks() {
        if (wifiLock != null && wifiLock.isHeld()) wifiLock.release();
        if (multicastLock != null && multicastLock.isHeld()) multicastLock.release();
    }
}
