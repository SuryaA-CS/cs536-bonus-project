package edu.purdue.cs536.sgai.glass;

import android.Manifest;
import android.annotation.SuppressLint;
import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.ImageFormat;
import android.graphics.Rect;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CameraMetadata;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.TotalCaptureResult;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.media.Image;
import android.media.ImageReader;
import android.media.MediaActionSound;
import android.os.Handler;
import android.os.HandlerThread;
import android.util.Log;
import android.util.Range;
import android.util.Size;

import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.Arrays;

/**
 * Takes still photos with the glasses' camera. While open, it runs a small low-frame-rate
 * preview (discarded) so auto-exposure and focus stay settled, which makes a snap instant.
 * Open it for the duration of a session only, to save battery.
 *
 * <p>The Air2's lens is wide-angle, so {@link #setZoom} crops the centre of the sensor
 * (digital zoom). The crop applies to both the photos and the preview auto-snap watches.
 */
final class SnapCamera {
    private static final String TAG = "SGAI.SnapCamera";
    /** Claude uses images up to ~1568 px on the long edge without downscaling them. */
    private static final int MAX_LONG_EDGE = 1568;

    interface Callback {
        /** On the camera thread. {@code jpeg} is null if the capture failed. */
        void onPhoto(byte[] jpeg, int width, int height);
    }

    /** Receives a tiny grayscale thumbnail of every preview frame (for auto-snap). */
    interface FrameListener {
        /** On the camera thread; {@code thumb} is ViewChangeDetector.W x H luma values. */
        void onPreviewFrame(int[] thumb, long timeMs);
    }

    private volatile FrameListener frameListener;

    void setFrameListener(FrameListener listener) {
        frameListener = listener;
    }

    private final Context context;
    private final MediaActionSound sound = new MediaActionSound();
    private HandlerThread thread;
    private Handler handler;
    private CameraDevice camera;
    private CameraCaptureSession session;
    private ImageReader preview;
    private ImageReader stills;
    private Size stillSize;
    private Rect activeArray;
    private float maxZoom = 1f;
    private volatile float zoom = 1f;
    private Range<Integer> previewFps;
    /** Frames of the unzoomed warm-up preview still to go (see {@link #startPreview}). Camera thread. */
    private int warmupFrames;
    /** Callbacks for captures in flight, in order. Camera thread only. */
    private final ArrayDeque<Callback> pending = new ArrayDeque<>();
    private volatile boolean open;

    SnapCamera(Context context) {
        this.context = context.getApplicationContext();
        sound.load(MediaActionSound.SHUTTER_CLICK);
    }

    boolean hasPermission() {
        return context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED;
    }

    boolean isReady() {
        return open && session != null;
    }

    @SuppressLint("MissingPermission") // hasPermission() is checked by the caller
    void open() {
        if (open) return;
        open = true;
        thread = new HandlerThread("snap-camera");
        thread.start();
        handler = new Handler(thread.getLooper());
        handler.post(() -> {
            try {
                CameraManager manager = (CameraManager) context.getSystemService(Context.CAMERA_SERVICE);
                String id = backCamera(manager);
                CameraCharacteristics chars = manager.getCameraCharacteristics(id);
                StreamConfigurationMap map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
                stillSize = pickStillSize(map.getOutputSizes(ImageFormat.JPEG));
                activeArray = chars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE);
                Float max = chars.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM);
                maxZoom = max != null ? max : 1f;
                Range<Integer> fps = lowestFpsRange(chars);
                previewFps = fps;
                preview = ImageReader.newInstance(640, 480, ImageFormat.YUV_420_888, 2);
                preview.setOnImageAvailableListener(r -> {
                    Image img = r.acquireLatestImage();
                    if (img == null) return;
                    try {
                        FrameListener l = frameListener;
                        if (l != null) l.onPreviewFrame(thumbnail(img), android.os.SystemClock.elapsedRealtime());
                    } finally {
                        img.close();
                    }
                }, handler);
                stills = ImageReader.newInstance(stillSize.getWidth(), stillSize.getHeight(), ImageFormat.JPEG, 2);
                stills.setOnImageAvailableListener(this::onStill, handler);
                Log.i(TAG, "camera " + id + " still " + stillSize + " preview fps " + fps
                        + " active array " + activeArray + " max zoom " + maxZoom);
                manager.openCamera(id, new CameraDevice.StateCallback() {
                    @Override
                    public void onOpened(CameraDevice device) {
                        camera = device;
                        if (!open) {
                            close();
                            return;
                        }
                        startSession();
                    }

                    @Override
                    public void onDisconnected(CameraDevice device) {
                        device.close();
                        camera = null;
                        session = null;
                    }

                    @Override
                    public void onError(CameraDevice device, int error) {
                        Log.e(TAG, "camera error " + error);
                        device.close();
                        camera = null;
                        session = null;
                    }
                }, handler);
            } catch (CameraAccessException | RuntimeException e) {
                Log.e(TAG, "could not open camera", e);
            }
        });
    }

    void close() {
        open = false;
        Handler h = handler;
        if (h == null) return;
        h.post(() -> {
            if (session != null) session.close();
            if (camera != null) camera.close();
            if (preview != null) preview.close();
            if (stills != null) stills.close();
            session = null;
            camera = null;
            preview = null;
            stills = null;
            thread.quitSafely();
        });
        handler = null;
    }

    /** Sets the digital zoom (1 = full view); takes effect on the preview right away. */
    void setZoom(float z) {
        if (z == zoom) return;
        zoom = z;
        Handler h = handler;
        if (h != null) h.post(() -> {
            if (session != null) startPreview(session);
        });
    }

    /** Centre crop of the sensor for the current zoom, or null for the full view. */
    private Rect cropRegion() {
        if (activeArray == null) return null;
        float z = Math.max(1f, Math.min(zoom, maxZoom));
        if (z <= 1f) return null;
        int w = Math.round(activeArray.width() / z);
        int h = Math.round(activeArray.height() / z);
        int left = activeArray.left + (activeArray.width() - w) / 2;
        int top = activeArray.top + (activeArray.height() - h) / 2;
        return new Rect(left, top, left + w, top + h);
    }

    private void applyZoom(CaptureRequest.Builder req) {
        Rect crop = cropRegion();
        if (crop != null) req.set(CaptureRequest.SCALER_CROP_REGION, crop);
    }

    /** Plays the shutter sound and captures one photo. Returns false if the camera isn't ready. */
    boolean snap(Callback callback) {
        return snap(callback, true);
    }

    /** @param withSound play the shutter sound (manual snaps); automatic snaps are silent */
    boolean snap(Callback callback, boolean withSound) {
        Handler h = handler;
        if (h == null || !isReady()) return false;
        if (withSound) sound.play(MediaActionSound.SHUTTER_CLICK);
        h.post(() -> {
            try {
                pending.add(callback);
                CaptureRequest.Builder req = camera.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE);
                req.addTarget(stills.getSurface());
                req.set(CaptureRequest.JPEG_QUALITY, (byte) 85);
                req.set(CaptureRequest.JPEG_ORIENTATION, 0); // sensor is mounted landscape
                applyZoom(req);
                session.capture(req.build(), null, handler);
            } catch (CameraAccessException | RuntimeException e) {
                Log.e(TAG, "capture failed", e);
                pending.remove(callback);
                callback.onPhoto(null, 0, 0);
            }
        });
        return true;
    }

    @SuppressWarnings("deprecation") // the List<Surface> overload is the one available on API 28
    private void startSession() {
        try {
            camera.createCaptureSession(Arrays.asList(preview.getSurface(), stills.getSurface()),
                    new CameraCaptureSession.StateCallback() {
                        @Override
                        public void onConfigured(CameraCaptureSession s) {
                            session = s;
                            warmupFrames = WARMUP_FRAMES;
                            startPreview(s);
                        }

                        @Override
                        public void onConfigureFailed(CameraCaptureSession s) {
                            Log.e(TAG, "camera session configuration failed");
                        }
                    }, handler);
        } catch (CameraAccessException e) {
            Log.e(TAG, "could not create session", e);
        }
    }

    /**
     * The Air2's camera driver ignores the zoom (crop) in the first requests after the camera
     * opens, and applies it only once the crop changes (it even reports the crop as applied).
     * So a freshly opened camera runs the preview unzoomed for {@link #WARMUP_FRAMES} frames,
     * then switches to the real zoom: that change is what makes the driver apply it.
     */
    private static final int WARMUP_FRAMES = 3;

    /** (Re)starts the repeating preview with the current zoom. Camera thread. */
    private void startPreview(CameraCaptureSession s) {
        Rect crop = warmupFrames > 0 && cropRegion() != null ? new Rect(activeArray) : cropRegion();
        try {
            CaptureRequest.Builder req = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
            req.addTarget(preview.getSurface());
            req.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, previewFps);
            req.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_PICTURE);
            if (crop != null) req.set(CaptureRequest.SCALER_CROP_REGION, crop);
            s.setRepeatingRequest(req.build(), new CameraCaptureSession.CaptureCallback() {
                @Override
                public void onCaptureCompleted(CameraCaptureSession cs, CaptureRequest r, TotalCaptureResult result) {
                    if (warmupFrames > 0 && cs == session && --warmupFrames == 0) startPreview(cs); // now zoom in
                }
            }, handler);
            Log.i(TAG, "preview zoom " + zoom + " crop " + crop + (warmupFrames > 0 ? " (warm-up)" : ""));
        } catch (CameraAccessException | RuntimeException e) {
            Log.e(TAG, "preview failed", e);
        }
    }

    private void onStill(ImageReader r) {
        Image img = r.acquireNextImage();
        if (img == null) return;
        byte[] jpeg;
        try {
            ByteBuffer buf = img.getPlanes()[0].getBuffer();
            jpeg = new byte[buf.remaining()];
            buf.get(jpeg);
        } finally {
            img.close();
        }
        Callback cb = pending.poll();
        if (cb != null) cb.onPhoto(jpeg, stillSize.getWidth(), stillSize.getHeight());
    }

    /**
     * Shrinks the frame's luma (Y) plane to a W x H thumbnail by averaging a 4x4 sample grid in
     * each block: about 12k pixel reads per frame, cheap enough for every preview frame.
     */
    private static int[] thumbnail(Image img) {
        int w = img.getWidth();
        int h = img.getHeight();
        Image.Plane y = img.getPlanes()[0];
        ByteBuffer buf = y.getBuffer();
        int rowStride = y.getRowStride();
        int pixelStride = y.getPixelStride();
        int tw = edu.purdue.cs536.sgai.common.ViewChangeDetector.W;
        int th = edu.purdue.cs536.sgai.common.ViewChangeDetector.H;
        int[] out = new int[tw * th];
        int bw = w / tw;
        int bh = h / th;
        for (int ty = 0; ty < th; ty++) {
            for (int tx = 0; tx < tw; tx++) {
                int sum = 0;
                for (int sy = 0; sy < 4; sy++) {
                    int row = ty * bh + sy * bh / 4 + bh / 8;
                    for (int sx = 0; sx < 4; sx++) {
                        int col = tx * bw + sx * bw / 4 + bw / 8;
                        sum += buf.get(row * rowStride + col * pixelStride) & 0xff;
                    }
                }
                out[ty * tw + tx] = sum / 16;
            }
        }
        return out;
    }

    /** Largest JPEG size within {@link #MAX_LONG_EDGE}, preferring 4:3 (slides, pages). */
    private static Size pickStillSize(Size[] sizes) {
        Size best = null;
        for (Size s : sizes) {
            if (Math.max(s.getWidth(), s.getHeight()) > MAX_LONG_EDGE) continue;
            if (best == null || score(s) > score(best)) best = s;
        }
        return best != null ? best : sizes[sizes.length - 1];
    }

    private static double score(Size s) {
        boolean fourThree = s.getWidth() * 3 == s.getHeight() * 4;
        return (fourThree ? 1e9 : 0) + (double) s.getWidth() * s.getHeight();
    }

    private static Range<Integer> lowestFpsRange(CameraCharacteristics chars) {
        Range<Integer>[] ranges = chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES);
        if (ranges == null || ranges.length == 0) return new Range<>(15, 15);
        Range<Integer> best = ranges[0];
        for (Range<Integer> r : ranges) if (r.getUpper() < best.getUpper()) best = r;
        return best;
    }

    private static String backCamera(CameraManager manager) throws CameraAccessException {
        for (String id : manager.getCameraIdList()) {
            Integer facing = manager.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING);
            if (facing != null && facing == CameraCharacteristics.LENS_FACING_BACK) return id;
        }
        return manager.getCameraIdList()[0];
    }
}
