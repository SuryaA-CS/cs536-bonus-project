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
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import edu.purdue.cs536.sgstream.protocol.BitrateController;
import edu.purdue.cs536.sgstream.protocol.ClockSync;
import edu.purdue.cs536.sgstream.protocol.Packet;
import edu.purdue.cs536.sgstream.protocol.Protocol;
import edu.purdue.cs536.sgstream.protocol.RateMeter;
import edu.purdue.cs536.sgstream.protocol.StreamInfo;
import edu.purdue.cs536.sgstream.protocol.TraceLog;

/**
 * Runs the camera/encoder and keeps a TCP connection to the phone, reconnecting as needed.
 *
 * <p>Encoded frames go through a bounded queue. If the network cannot keep up and the queue
 * fills, frames are dropped until the next key frame (and one is requested immediately), so
 * the receiver never sees a frame that references a dropped one.
 *
 * <p>BONUS-PartD adds two options, both off unless the phone turns them on (CTRL_OPTIONS, sent
 * when the glasses connect and whenever a switch changes on the phone):
 * <ul>
 *   <li><b>Adaptive Bitrate</b>: every 500 ms a {@link BitrateController} looks at the send
 *       queue, drops, round-trip time and the rate actually sent, and lowers or raises the
 *       encoder's bitrate (AIMD, between 250 kbps and the configured bitrate).</li>
 *   <li><b>Age-Based Drops</b>: a frame captured more than {@link #MAX_FRAME_AGE_MS} ms ago is
 *       not sent; it and the frames queued behind it are dropped and the stream resumes at the
 *       next key frame (requested at once). The socket's send buffer is also kept small, so
 *       frames can't pile up in the kernel where they can no longer be dropped.</li>
 * </ul>
 * With both off, the sender behaves exactly as before.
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
    // Cumulative counters for Part C traces (the UI's RateMeter is reset on every sample).
    private final AtomicLong sentFrames = new AtomicLong();
    private final AtomicLong sentBytes = new AtomicLong();
    private TraceLog statsLog;
    private volatile TraceLog downlinkLog;
    private TraceLog eventLog;
    private Thread statsThread;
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
    /** The current connection attempt reached the phone (for PhoneLocator.report). */
    private volatile boolean reachedPhone;
    /** Part C: the label being traced (null when not tracing). */
    private volatile String traceLabel;
    private volatile long traceStartedMs;
    /** Non-video packets to send (trace files), sent by the network thread between frames. */
    private final ConcurrentLinkedQueue<Packet> controlOut = new ConcurrentLinkedQueue<>();
    private WifiManager.WifiLock wifiLock;
    private WifiManager.MulticastLock multicastLock;

    // ---- BONUS-PartD options ----
    /** Frames older than this (capture to send) are dropped when Age-Based Drops is on. */
    static final long MAX_FRAME_AGE_MS = 300;
    /** Socket send buffer with Age-Based Drops on (default is ~200+ KB, i.e. ~1 s of video). */
    private static final int SMALL_SEND_BUFFER = 32 * 1024;
    private volatile boolean adaptiveBitrate;
    private volatile boolean ageDrops;
    private final BitrateController bitrateController;
    /** Encoder target bitrate now (the configured one unless Adaptive Bitrate lowered it). */
    private volatile int targetBitrate;
    private final AtomicLong droppedAge = new AtomicLong();
    /** Serializes queueing a frame (camera thread) with an age-based flush (network thread). */
    private final Object frameLock = new Object();
    private Thread bitrateThread;

    GlassStreamer(Context context, StreamConfig config, Listener listener) {
        this.context = context.getApplicationContext();
        this.config = config;
        this.listener = listener;
        this.encoder = new CameraEncoder(context, config, this);
        this.bitrateController = new BitrateController(config.bitrateBps);
        this.targetBitrate = config.bitrateBps;
    }

    void start() throws Exception {
        running = true;
        startTrace(config.trace);
        acquireWifiLocks();
        encoder.start();
        traceEvent("encoder_started", resolution());
        networkThread = new Thread(this::networkLoop, "glass-network");
        networkThread.start();
        bitrateThread = new Thread(this::bitrateLoop, "glass-bitrate");
        bitrateThread.setDaemon(true);
        bitrateThread.start();
    }

    void stop() {
        running = false;
        closeSocket();
        if (networkThread != null) networkThread.interrupt();
        if (statsThread != null) statsThread.interrupt();
        if (bitrateThread != null) bitrateThread.interrupt();
        encoder.stop();
        releaseWifiLocks();
        stopTrace();
    }

    // ---- Part C traces: glass_stats.csv (every second), glass_events.csv, glass_downlink.csv ----
    // Started by "--es trace <label>" (adb) or by the phone (CTRL_TRACE_START); on
    // CTRL_TRACE_STOP the files are sent to the phone and deleted here.

    private synchronized void startTrace(String label) {
        if (label == null || label.isEmpty() || label.equals(traceLabel)) return;
        if (traceLabel != null) stopTrace();
        java.io.File dir = traceDir(label);
        try {
            statsLog = TraceLog.create(dir, "glass_stats.csv", "wall_us,state,sent_frames_total,"
                    + "sent_bytes_total,dropped_network_total,skipped_encoder_total,queue_len,rtt_ms,"
                    + "clock_offset_ms,clock_synced,target_bitrate_bps,dropped_age_total,adaptive_bitrate,age_drops");
            eventLog = TraceLog.create(dir, "glass_events.csv", "wall_us,event,detail");
            // Every control message from the phone (the downlink). For pongs, phone_wall_us is
            // when the phone sent it, so recv + clock_offset - phone_wall is the one-way latency.
            downlinkLog = TraceLog.create(dir, "glass_downlink.csv",
                    "recv_wall_us,type,bytes,phone_wall_us,clock_offset_us,clock_synced");
            eventLog.event("trace_start", label);
            eventLog.event("options", optionsText());
        } catch (IOException e) {
            Log.e(TAG, "could not start trace", e);
            return;
        }
        traceLabel = label;
        traceStartedMs = System.currentTimeMillis();
        Log.i(TAG, "tracing to traces/" + label);
        TraceLog mine = statsLog;
        statsThread = new Thread(() -> {
            while (running) {
                TraceLog log = statsLog;
                if (log == null || log != mine) break; // this trace was stopped (or replaced)
                long rtt = clock.lastRttUs();
                log.row(System.currentTimeMillis() * 1000, state, sentFrames.get(), sentBytes.get(),
                        droppedFrames.get(), encoder.skippedCaptures(), queue.size(),
                        rtt < 0 ? "" : String.format(java.util.Locale.US, "%.1f", rtt / 1000.0),
                        String.format(java.util.Locale.US, "%.1f", clock.offsetUs() / 1000.0),
                        clock.isSynced() ? 1 : 0, targetBitrate, droppedAge.get(),
                        adaptiveBitrate ? 1 : 0, ageDrops ? 1 : 0);
                try {
                    Thread.sleep(1000);
                } catch (InterruptedException e) {
                    break;
                }
            }
        }, "glass-trace");
        statsThread.setDaemon(true);
        statsThread.start();
    }

    private java.io.File traceDir(String label) {
        return new java.io.File(context.getFilesDir(), "traces/" + label);
    }

    private synchronized void stopTrace() {
        traceLabel = null;
        TraceLog e = eventLog;
        if (e != null) e.event("trace_stop", "");
        if (statsLog != null) statsLog.close();
        TraceLog d = downlinkLog;
        downlinkLog = null;
        if (d != null) d.close();
        if (e != null) e.close();
        statsLog = null;
        eventLog = null;
    }

    /** Stops tracing and queues the trace files for the phone, then a TRACE_DONE (also when not tracing). */
    private synchronized void uploadTrace() {
        String label = traceLabel;
        if (label != null) {
            stopTrace();
            java.io.File dir = traceDir(label);
            OwnLog.dump(new java.io.File(dir, "glass_logcat.txt"), traceStartedMs);
            java.io.File[] files = dir.listFiles();
            if (files != null) {
                java.util.Arrays.sort(files);
                for (java.io.File f : files) {
                    try {
                        controlOut.add(Protocol.traceFile(f.getName(), java.nio.file.Files.readAllBytes(f.toPath())));
                    } catch (IOException ex) {
                        Log.w(TAG, "could not read " + f, ex);
                    }
                }
            }
            Log.i(TAG, "sending trace " + label + " to the phone (" + (files == null ? 0 : files.length) + " files)");
        }
        controlOut.add(new Packet(Protocol.TYPE_TRACE_DONE, 0, 0, 0, System.currentTimeMillis() * 1000, new byte[0]));
        if (label != null) deleteWhenSent(label);
    }

    /** Deletes a trace once its packets have left (they hold copies of the bytes, so right away). */
    private void deleteWhenSent(String label) {
        java.io.File dir = traceDir(label);
        java.io.File[] files = dir.listFiles();
        if (files != null) for (java.io.File f : files) //noinspection ResultOfMethodCallIgnored
            f.delete();
        //noinspection ResultOfMethodCallIgnored
        dir.delete();
    }

    private void traceEvent(String event, String detail) {
        TraceLog e = eventLog;
        if (e != null) e.event(event, detail);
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
        synchronized (frameLock) {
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
            reachedPhone = false;
            try {
                streamTo(found.address);
            } catch (IOException e) {
                if (running) Log.w(TAG, "connection to " + target + " ended", e);
                if (running) setState("disconnected: " + e.getMessage());
            } finally {
                connected = false;
                closeSocket();
                locator.report(found, reachedPhone);
            }
            sleep(RETRY_DELAY_MS);
        }
    }

    private void streamTo(InetSocketAddress address) throws IOException {
        setState("connecting");
        Socket s = new Socket();
        socket = s;
        s.setTcpNoDelay(true);
        if (ageDrops) s.setSendBufferSize(SMALL_SEND_BUFFER);
        s.connect(address, CONNECT_TIMEOUT_MS);
        reachedPhone = true;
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
        if (adaptiveBitrate) applyBitrate(bitrateController.bitrate(), "reconnected");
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
            Packet c;
            while ((c = controlOut.poll()) != null) { // trace files for the phone
                c.writeTo(out);
                out.flush();
            }
            Packet p;
            try {
                p = queue.poll(100, TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                break;
            }
            if (p == null) continue;
            if (ageDrops && p.type == Protocol.TYPE_FRAME && frameAgeMs(p) > MAX_FRAME_AGE_MS) {
                dropStale(p);
                continue;
            }
            p.writeTo(out);
            if (queue.isEmpty()) out.flush();
            if (p.type == Protocol.TYPE_FRAME) {
                sentMeter.add(p.payload.length);
                sentFrames.incrementAndGet();
                sentBytes.addAndGet(p.payload.length);
            }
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
                    long recvUs = System.currentTimeMillis() * 1000;
                    long phoneUs = 0;
                    int bytes = 1;
                    String startLabel = null;
                    if (b == Protocol.CTRL_REQUEST_KEYFRAME) {
                        encoder.requestKeyFrame();
                    } else if (b == Protocol.CTRL_PONG) {
                        long t0 = in.readLong();
                        long t1 = in.readLong();
                        recvUs = System.currentTimeMillis() * 1000;
                        clock.addSample(t0, t1, recvUs);
                        phoneUs = t1;
                        bytes = 17;
                    } else if (b == Protocol.CTRL_TRACE_START) {
                        startLabel = Protocol.readTraceStart(in);
                        bytes = Protocol.encodeTraceStart(startLabel).length;
                    } else if (b == Protocol.CTRL_OPTIONS) {
                        int bits = Protocol.readOptions(in);
                        bytes = 2;
                        setOptions((bits & Protocol.OPTION_ADAPTIVE_BITRATE) != 0,
                                (bits & Protocol.OPTION_AGE_DROPS) != 0);
                    }
                    TraceLog d = downlinkLog;
                    if (d != null) {
                        d.row(recvUs, String.valueOf((char) b), bytes, phoneUs == 0 ? "" : phoneUs,
                                clock.offsetUs(), clock.isSynced() ? 1 : 0);
                    }
                    if (startLabel != null) startTrace(startLabel);
                    else if (b == Protocol.CTRL_TRACE_STOP) uploadTrace();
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

    // ---- BONUS-PartD: Adaptive Bitrate and Age-Based Drops ----

    /** Turns the options on or off (from the phone). Takes effect at once. */
    private void setOptions(boolean abr, boolean age) {
        if (abr == adaptiveBitrate && age == ageDrops) return;
        boolean wasAbr = adaptiveBitrate;
        adaptiveBitrate = abr;
        ageDrops = age;
        Log.i(TAG, "options: " + optionsText());
        traceEvent("options", optionsText());
        Socket s = socket;
        if (s != null && age) {
            try {
                s.setSendBufferSize(SMALL_SEND_BUFFER);
            } catch (IOException e) {
                Log.w(TAG, "could not set the send buffer", e);
            }
        }
        // Turning age drops off keeps the small buffer until the next connection (setting any size
        // would disable the system's automatic sizing, which is what "off" uses).
        if (abr && !wasAbr) {
            bitrateController.reset(System.currentTimeMillis());
        } else if (!abr && wasAbr) {
            applyBitrate(config.bitrateBps, "adaptive bitrate off");
        }
    }

    String optionsText() {
        return "adaptive_bitrate=" + (adaptiveBitrate ? "on" : "off") + " age_drops=" + (ageDrops ? "on" : "off");
    }

    boolean adaptiveBitrate() { return adaptiveBitrate; }

    boolean ageDrops() { return ageDrops; }

    int targetBitrate() { return targetBitrate; }

    long droppedAge() { return droppedAge.get(); }

    /** How long ago a frame was captured (frames are stamped with capture time + clock offset). */
    private long frameAgeMs(Packet p) {
        return (System.currentTimeMillis() * 1000 + clock.offsetUs() - p.wallClockUs) / 1000;
    }

    /**
     * Drops a stale frame and everything queued behind it, keeping codec config and any key
     * frame queued meanwhile (with the frames after it), so the phone never gets a frame whose
     * reference was dropped.
     */
    private void dropStale(Packet stale) {
        int dropped = 1;
        synchronized (frameLock) {
            java.util.List<Packet> rest = new java.util.ArrayList<>();
            queue.drainTo(rest);
            int lastKey = -1;
            for (int i = 0; i < rest.size(); i++) {
                Packet q = rest.get(i);
                if (q.type == Protocol.TYPE_FRAME && (q.flags & Protocol.FLAG_KEYFRAME) != 0) lastKey = i;
            }
            for (int i = 0; i < rest.size(); i++) {
                Packet q = rest.get(i);
                if (q.type != Protocol.TYPE_FRAME || (lastKey >= 0 && i >= lastKey)) {
                    queue.offer(q);
                } else {
                    dropped++;
                }
            }
            if (lastKey < 0) waitingForKeyFrame = true;
        }
        droppedAge.addAndGet(dropped);
        droppedFrames.addAndGet(dropped);
        encoder.requestKeyFrame();
        traceEvent("age_drop", dropped + " frames, oldest " + frameAgeMs(stale) + " ms old");
    }

    /** Samples the network every 500 ms and adjusts the bitrate while Adaptive Bitrate is on. */
    private void bitrateLoop() {
        long lastBytes = sentBytes.get();
        long lastDropped = droppedFrames.get();
        long lastSampleMs = System.currentTimeMillis();
        double sentBps = 0;
        while (running) {
            try {
                Thread.sleep(BitrateController.SAMPLE_MS);
            } catch (InterruptedException e) {
                return;
            }
            long now = System.currentTimeMillis();
            long bytes = sentBytes.get();
            long dropped = droppedFrames.get();
            if (now > lastSampleMs) sentBps = (bytes - lastBytes) * 8000.0 / (now - lastSampleMs);
            boolean droppedNow = dropped > lastDropped;
            lastBytes = bytes;
            lastDropped = dropped;
            lastSampleMs = now;
            if (!adaptiveBitrate || !connected) continue;
            Packet head = queue.peek();
            long queueDelay = head != null && head.type == Protocol.TYPE_FRAME ? Math.max(0, frameAgeMs(head)) : 0;
            int next = bitrateController.update(now, queue.size(), queueDelay, rttMs(), droppedNow, sentBps);
            if (next > 0) applyBitrate(next, bitrateController.lastReason());
        }
    }

    private void applyBitrate(int bps, String reason) {
        targetBitrate = bps;
        encoder.setBitrate(bps);
        Log.i(TAG, "bitrate " + bps / 1000 + " kbps (" + reason + ")");
        traceEvent("bitrate", bps + " " + reason);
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
        traceEvent("state", newState + (target.equals("-") ? "" : " " + target));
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
