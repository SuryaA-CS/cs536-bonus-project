package edu.purdue.cs536.sgstream.phone;

import android.media.MediaCodec;
import android.media.MediaFormat;
import android.os.Build;
import android.util.Log;
import android.view.Surface;

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;

import edu.purdue.cs536.sgstream.protocol.Packet;
import edu.purdue.cs536.sgstream.protocol.RateMeter;
import edu.purdue.cs536.sgstream.protocol.StreamInfo;

/**
 * Decodes the relayed H.264 stream onto the phone's screen. A single thread owns the
 * MediaCodec; the surface, stream info and parameter sets are handed over through volatile
 * fields and a generation counter, and the thread (re)creates the codec whenever they change.
 * Frames are rendered as soon as they are decoded (no buffering) to keep latency low.
 */
final class VideoDecoder {
    private static final String TAG = "SGS.VideoDecoder";

    interface Listener {
        /** The decoder needs a key frame to (re)start. */
        void onNeedKeyFrame();
    }

    private final Listener listener;
    private final ArrayBlockingQueue<Packet> frames = new ArrayBlockingQueue<>(30);
    private final RateMeter renderMeter = new RateMeter();
    /** Part C: frames queued into the codec, by presentation time, until they are shown. */
    private final java.util.Map<Long, Packet> inFlight = new java.util.HashMap<>();
    private final java.util.function.Supplier<edu.purdue.cs536.sgstream.protocol.TraceLog> displayLog;

    private volatile Surface surface;
    private volatile StreamInfo info;
    private volatile byte[] csd;
    private volatile int generation;
    private volatile boolean running;
    private Thread thread;

    /** @param displayLog where to log each frame shown on screen (null when not tracing) */
    VideoDecoder(Listener listener, java.util.function.Supplier<edu.purdue.cs536.sgstream.protocol.TraceLog> displayLog) {
        this.listener = listener;
        this.displayLog = displayLog;
    }

    void start() {
        running = true;
        thread = new Thread(this::loop, "decoder");
        thread.start();
    }

    void stop() {
        running = false;
        if (thread != null) {
            thread.interrupt();
            try {
                thread.join(1000);
            } catch (InterruptedException ignored) {
            }
        }
    }

    void setSurface(Surface s) {
        surface = s;
        generation++;
    }

    void setStreamInfo(StreamInfo i) {
        StreamInfo old = info;
        if (old != null && old.width == i.width && old.height == i.height) return;
        info = i;
        generation++;
    }

    void setConfig(byte[] c) {
        if (Arrays.equals(c, csd)) return; // same parameter sets: keep the running decoder
        csd = c;
        generation++;
    }

    void submit(Packet frame) {
        if (!frames.offer(frame)) {
            // Decoder fell behind; start over from the next key frame.
            frames.clear();
            generation++;
        }
    }

    RateMeter.Rate sampleRendered() {
        return renderMeter.sample();
    }

    private void loop() {
        MediaCodec codec = null;
        int applied = -1;
        boolean needKeyFrame = true;
        MediaCodec.BufferInfo outInfo = new MediaCodec.BufferInfo();
        while (running) {
            int gen = generation;
            if (gen != applied) {
                applied = gen;
                release(codec);
                codec = null;
                if (surface != null && surface.isValid() && info != null && csd != null) {
                    try {
                        codec = create(surface, info, csd);
                        needKeyFrame = true;
                        listener.onNeedKeyFrame();
                    } catch (Exception e) {
                        Log.e(TAG, "decoder setup failed", e);
                        sleep(500);
                        applied = -1; // retry
                    }
                }
            }
            Packet p;
            try {
                p = frames.poll(10, TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                break;
            }
            if (codec == null) continue;
            try {
                if (p != null && !(needKeyFrame && !p.isKeyFrame())) {
                    needKeyFrame = false;
                    int in = codec.dequeueInputBuffer(20_000);
                    if (in >= 0) {
                        ByteBuffer buf = codec.getInputBuffer(in);
                        buf.clear();
                        buf.put(p.payload);
                        codec.queueInputBuffer(in, 0, p.payload.length, p.ptsUs, 0);
                        if (inFlight.size() > 120) inFlight.clear(); // frames the codec dropped
                        inFlight.put(p.ptsUs, p);
                    } else {
                        needKeyFrame = true; // dropped input; resync to avoid artifacts
                    }
                }
                int out;
                while ((out = codec.dequeueOutputBuffer(outInfo, 0)) >= 0) {
                    codec.releaseOutputBuffer(out, true);
                    renderMeter.add(outInfo.size);
                    logShown(inFlight.remove(outInfo.presentationTimeUs));
                }
            } catch (IllegalStateException e) {
                Log.w(TAG, "decoder error, recreating", e);
                applied = -1;
                sleep(200);
            }
        }
        release(codec);
    }

    /**
     * Part C playback trace: a frame released to the screen (it appears at the next display
     * refresh). Latency from capture uses the glasses' timestamp in the phone's clock.
     */
    private void logShown(Packet p) {
        edu.purdue.cs536.sgstream.protocol.TraceLog log = displayLog.get();
        if (log == null || p == null) return;
        long now = System.currentTimeMillis() * 1000;
        boolean synced = p.isClockSynced();
        log.row(now, p.seq, p.ptsUs, p.wallClockUs, synced ? 1 : 0,
                synced ? String.format(java.util.Locale.US, "%.1f", (now - p.wallClockUs) / 1000.0) : "");
    }

    private static MediaCodec create(Surface surface, StreamInfo info, byte[] csd) throws Exception {
        MediaFormat format = AvcFormats.create(info, csd);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            format.setInteger(MediaFormat.KEY_LOW_LATENCY, 1);
        }
        MediaCodec codec = MediaCodec.createDecoderByType(AvcFormats.MIME);
        codec.configure(format, surface, null, 0);
        codec.start();
        Log.i(TAG, "decoder " + codec.getName() + " for " + info);
        return codec;
    }

    private static void release(MediaCodec codec) {
        if (codec == null) return;
        try {
            codec.stop();
        } catch (Exception ignored) {
        }
        codec.release();
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignored) {
        }
    }
}
