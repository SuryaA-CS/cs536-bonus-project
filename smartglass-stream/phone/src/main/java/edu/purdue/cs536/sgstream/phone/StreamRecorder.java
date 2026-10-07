package edu.purdue.cs536.sgstream.phone;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.media.MediaCodec;
import android.media.MediaMuxer;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import android.util.Log;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import edu.purdue.cs536.sgstream.protocol.Packet;
import edu.purdue.cs536.sgstream.protocol.StreamInfo;

/**
 * Records the glasses' stream to an MP4 for up to {@link #MAX_DURATION_US}, then saves it to
 * the phone's Download/SmartGlass folder (visible in the Files app).
 *
 * <p>The encoded H.264 frames are written into the MP4 as they are (no re-encoding), so
 * recording costs almost no CPU and keeps the original quality. All muxer work runs on one
 * background thread, so recording never slows down the live relay.
 */
final class StreamRecorder {
    private static final String TAG = "SGS.StreamRecorder";
    static final long MAX_DURATION_US = 60_000_000;
    static final String FOLDER = "SmartGlass";

    interface Listener {
        /** Called on the recorder thread. {@code savedAs} is null if nothing was saved. */
        void onRecordingFinished(String savedAs, String error, double seconds);
    }

    private final Context context;
    private final Listener listener;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "recorder");
        t.setDaemon(true);
        return t;
    });

    private volatile boolean active;
    private volatile long recordedUs;

    // Owned by the worker thread.
    private MediaMuxer muxer;
    private File tempFile;
    private String fileName;
    private int track = -1;
    private long firstPtsUs = -1;
    private long lastSampleUs = -1;
    private int samples;

    StreamRecorder(Context context, Listener listener) {
        this.context = context.getApplicationContext();
        this.listener = listener;
    }

    boolean isActive() {
        return active;
    }

    /** Seconds of video recorded so far. */
    double recordedSeconds() {
        return recordedUs / 1e6;
    }

    /** Starts recording; the first frame written is the next key frame. */
    void start(StreamInfo info, byte[] csd) {
        if (active) return;
        active = true;
        recordedUs = 0;
        worker.execute(() -> open(info, csd));
    }

    /** Called from the ingest thread for every frame received from the glasses. */
    void onFrame(Packet frame) {
        if (active) worker.execute(() -> write(frame));
    }

    /** Stops early and saves what has been recorded. Safe to call when not recording. */
    void stop() {
        if (!active) return;
        active = false;
        worker.execute(this::finish);
    }

    private void open(StreamInfo info, byte[] csd) {
        try {
            fileName = "glasses-" + new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date()) + ".mp4";
            tempFile = new File(context.getCacheDir(), fileName);
            muxer = new MediaMuxer(tempFile.getPath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            track = muxer.addTrack(AvcFormats.create(info, csd));
            muxer.start();
            firstPtsUs = -1;
            lastSampleUs = -1;
            samples = 0;
            Log.i(TAG, "recording " + info + " to " + tempFile);
        } catch (IOException | RuntimeException e) {
            Log.e(TAG, "could not start recording", e);
            if (muxer != null) {
                try {
                    muxer.release();
                } catch (RuntimeException ignored) {
                }
                muxer = null;
            }
            cleanup();
            active = false;
            listener.onRecordingFinished(null, "could not start recording: " + e.getMessage(), 0);
        }
    }

    private void write(Packet frame) {
        if (muxer == null) return;
        // The file must start with a key frame to be playable.
        if (firstPtsUs < 0 && !frame.isKeyFrame()) return;
        if (firstPtsUs < 0) firstPtsUs = frame.ptsUs;
        long t = frame.ptsUs - firstPtsUs;
        if (t >= MAX_DURATION_US) {
            active = false;
            finish();
            return;
        }
        if (t <= lastSampleUs) t = lastSampleUs + 1; // MP4 needs strictly increasing timestamps
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        info.set(0, frame.payload.length, t, frame.isKeyFrame() ? MediaCodec.BUFFER_FLAG_KEY_FRAME : 0);
        try {
            muxer.writeSampleData(track, ByteBuffer.wrap(frame.payload), info);
            lastSampleUs = t;
            samples++;
            recordedUs = t;
        } catch (RuntimeException e) {
            Log.e(TAG, "write failed", e);
            active = false;
            finish();
        }
    }

    private void finish() {
        if (muxer == null) return; // already finished (e.g. time limit hit, then Stop tapped)
        double seconds = recordedUs / 1e6;
        String error = null;
        String savedAs = null;
        try {
            if (samples == 0) {
                error = "no video was received";
                muxer.release();
            } else {
                muxer.stop();
                muxer.release();
                savedAs = publish(tempFile, fileName);
                Log.i(TAG, "saved " + samples + " frames (" + seconds + " s) to " + savedAs);
            }
        } catch (IOException | RuntimeException e) {
            Log.e(TAG, "could not save recording", e);
            error = "could not save: " + e.getMessage();
        } finally {
            muxer = null;
            cleanup();
        }
        listener.onRecordingFinished(savedAs, error, seconds);
    }

    /** Copies the finished file into Download/SmartGlass and returns a user-facing path. */
    private String publish(File file, String name) throws IOException {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ContentResolver resolver = context.getContentResolver();
            ContentValues values = new ContentValues();
            values.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
            values.put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4");
            values.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/" + FOLDER);
            values.put(MediaStore.MediaColumns.IS_PENDING, 1);
            Uri uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
            if (uri == null) throw new IOException("MediaStore refused the file");
            try (InputStream in = new FileInputStream(file);
                 OutputStream out = resolver.openOutputStream(uri)) {
                if (out == null) throw new IOException("cannot open " + uri);
                copy(in, out);
            } catch (IOException e) {
                resolver.delete(uri, null, null);
                throw e;
            }
            values.clear();
            values.put(MediaStore.MediaColumns.IS_PENDING, 0);
            resolver.update(uri, values, null, null);
            return Environment.DIRECTORY_DOWNLOADS + "/" + FOLDER + "/" + name;
        }
        // Android 9: the shared Download folder needs a storage permission, so use the app's
        // own Movies folder (Android/data/<package>/files/Movies), which needs none.
        File dir = context.getExternalFilesDir(Environment.DIRECTORY_MOVIES);
        if (dir == null) throw new IOException("no external storage");
        File dest = new File(dir, name);
        try (InputStream in = new FileInputStream(file); OutputStream out = new java.io.FileOutputStream(dest)) {
            copy(in, out);
        }
        return dest.getPath();
    }

    private static void copy(InputStream in, OutputStream out) throws IOException {
        byte[] buf = new byte[64 * 1024];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
    }

    private void cleanup() {
        if (tempFile != null && tempFile.exists() && !tempFile.delete()) {
            Log.w(TAG, "could not delete " + tempFile);
        }
        tempFile = null;
    }
}
