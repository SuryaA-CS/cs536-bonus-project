package edu.purdue.cs536.sgstream.glass;

import android.Manifest;
import android.annotation.SuppressLint;
import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.ImageFormat;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CameraMetadata;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.media.Image;
import android.media.ImageReader;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import android.util.Log;
import android.util.Range;
import android.util.Size;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Captures YUV frames from the camera and encodes them with the hardware H.264 encoder,
 * handing every encoded buffer to a {@link Sink}.
 *
 * <p>Frames are copied into the encoder's input buffers (NV12 or I420) rather than using an
 * encoder input surface, because the glasses' Unisoc encoder (OMX.sprd.h264.encoder) does
 * not support surface input. Everything (camera callbacks, image callbacks, codec callbacks)
 * runs on one handler thread, so no locking is needed.
 */
final class CameraEncoder {
    private static final String TAG = "SGS.CameraEncoder";
    private static final String MIME = MediaFormat.MIMETYPE_VIDEO_AVC;
    private static final int NV12 = MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar;
    private static final int I420 = MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar;

    interface Sink {
        void onCodecConfig(byte[] csd, long ptsUs);

        void onFrame(byte[] data, long ptsUs, long captureWallClockUs, boolean keyFrame);

        void onError(String message, Throwable t);
    }

    private final Context context;
    private final StreamConfig config;
    private final Sink sink;
    private final ArrayDeque<Integer> freeInputs = new ArrayDeque<>();
    private final AtomicLong skippedCaptures = new AtomicLong();

    private HandlerThread thread;
    private Handler handler;
    private MediaCodec codec;
    private ImageReader reader;
    private CameraDevice camera;
    private CameraCaptureSession session;
    private volatile boolean running;
    private boolean sawConfig;
    private boolean realtimeTimestamps;

    private String cameraId;
    private Size size;
    private int fps;
    private int colorFormat;
    private int stride;
    private int sliceHeight;
    private byte[] frameBuf;
    private byte[] rowBuf;

    CameraEncoder(Context context, StreamConfig config, Sink sink) {
        this.context = context.getApplicationContext();
        this.config = config;
        this.sink = sink;
    }

    String cameraId() { return cameraId; }

    int width() { return size == null ? 0 : size.getWidth(); }

    int height() { return size == null ? 0 : size.getHeight(); }

    int fps() { return fps; }

    /** Camera frames dropped because the encoder had no free input buffer. */
    long skippedCaptures() { return skippedCaptures.get(); }

    /** Picks the camera, size and color format, then starts the encoder and opens the camera. */
    void start() throws Exception {
        if (context.checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            throw new SecurityException("Camera permission not granted");
        }
        CameraManager manager = (CameraManager) context.getSystemService(Context.CAMERA_SERVICE);
        cameraId = config.cameraId != null ? config.cameraId : pickBackCamera(manager);
        CameraCharacteristics chars = manager.getCameraCharacteristics(cameraId);
        Integer tsSource = chars.get(CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE);
        realtimeTimestamps = tsSource != null
                && tsSource == CameraMetadata.SENSOR_INFO_TIMESTAMP_SOURCE_REALTIME;
        Range<Integer> fpsRange = pickFpsRange(chars, config.fps);
        fps = fpsRange.getUpper();

        thread = new HandlerThread("camera-encoder");
        thread.start();
        handler = new Handler(thread.getLooper());

        codec = MediaCodec.createEncoderByType(MIME);
        MediaCodecInfo.CodecCapabilities caps = codec.getCodecInfo().getCapabilitiesForType(MIME);
        colorFormat = pickColorFormat(caps.colorFormats);
        size = pickSize(chars, caps);
        MediaFormat format = buildFormat(caps);
        Log.i(TAG, "camera " + cameraId + " " + size + " fps " + fpsRange + " codec " + codec.getName()
                + " colorFormats " + Arrays.toString(caps.colorFormats) + " format " + format);
        codec.setCallback(codecCallback, handler);
        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
        MediaFormat input = codec.getInputFormat();
        stride = input.containsKey(MediaFormat.KEY_STRIDE) ? input.getInteger(MediaFormat.KEY_STRIDE) : 0;
        sliceHeight = input.containsKey(MediaFormat.KEY_SLICE_HEIGHT)
                ? input.getInteger(MediaFormat.KEY_SLICE_HEIGHT) : 0;
        if (stride < size.getWidth()) stride = size.getWidth();
        if (sliceHeight < size.getHeight()) sliceHeight = size.getHeight();
        frameBuf = new byte[stride * sliceHeight * 3 / 2];
        Log.i(TAG, "encoder input " + input + " -> stride " + stride + " sliceHeight " + sliceHeight);

        reader = ImageReader.newInstance(size.getWidth(), size.getHeight(), ImageFormat.YUV_420_888, 3);
        reader.setOnImageAvailableListener(this::onImage, handler);
        codec.start();
        running = true;
        openCamera(manager, fpsRange);
    }

    void stop() {
        running = false;
        if (handler == null) return;
        // Tear down on the camera thread so callbacks never race with release().
        handler.post(() -> {
            try {
                if (session != null) session.close();
            } catch (Exception ignored) {
            }
            if (camera != null) camera.close();
            try {
                if (codec != null) {
                    codec.stop();
                    codec.release();
                }
            } catch (Exception e) {
                Log.w(TAG, "codec release", e);
            }
            if (reader != null) reader.close();
            session = null;
            camera = null;
            codec = null;
            reader = null;
            thread.quitSafely();
        });
    }

    void requestKeyFrame() {
        Handler h = handler;
        if (h == null) return;
        h.post(() -> {
            if (codec == null || !running) return;
            try {
                Bundle params = new Bundle();
                params.putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0);
                codec.setParameters(params);
            } catch (IllegalStateException e) {
                Log.w(TAG, "key frame request failed", e);
            }
        });
    }

    /**
     * BONUS-PartD "Adaptive Bitrate": changes the encoder's target bitrate while it runs
     * (MediaCodec.PARAMETER_KEY_VIDEO_BITRATE, Android 4.4+). Takes effect within a few frames.
     */
    void setBitrate(int bps) {
        Handler h = handler;
        if (h == null) return;
        h.post(() -> {
            if (codec == null || !running) return;
            try {
                Bundle params = new Bundle();
                params.putInt(MediaCodec.PARAMETER_KEY_VIDEO_BITRATE, bps);
                codec.setParameters(params);
            } catch (IllegalStateException e) {
                Log.w(TAG, "bitrate change failed", e);
            }
        });
    }

    private MediaFormat buildFormat(MediaCodecInfo.CodecCapabilities caps) {
        MediaFormat format = MediaFormat.createVideoFormat(MIME, size.getWidth(), size.getHeight());
        format.setInteger(MediaFormat.KEY_COLOR_FORMAT, colorFormat);
        format.setInteger(MediaFormat.KEY_BIT_RATE, config.bitrateBps);
        format.setInteger(MediaFormat.KEY_FRAME_RATE, fps);
        // A key frame every second bounds how long a new viewer (or a viewer recovering
        // from drops) waits for a decodable picture.
        format.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1);
        if (caps.getEncoderCapabilities().isBitrateModeSupported(
                MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR)) {
            format.setInteger(MediaFormat.KEY_BITRATE_MODE,
                    MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR);
        }
        // Baseline profile has no B-frames, so frames leave the encoder in display order.
        // Android 9 rejects a profile without a level, so pass the highest supported one.
        int level = -1;
        for (MediaCodecInfo.CodecProfileLevel pl : caps.profileLevels) {
            if (pl.profile == MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline) {
                level = Math.max(level, pl.level);
            }
        }
        if (level > 0) {
            format.setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline);
            format.setInteger(MediaFormat.KEY_LEVEL, level);
        }
        return format;
    }

    private static int pickColorFormat(int[] supported) {
        for (int preferred : new int[] {NV12, I420}) {
            for (int f : supported) {
                if (f == preferred) return f;
            }
        }
        throw new IllegalStateException("Encoder supports neither NV12 nor I420: " + Arrays.toString(supported));
    }

    // ---- camera ----

    @SuppressLint("MissingPermission") // checked in start()
    private void openCamera(CameraManager manager, Range<Integer> fpsRange) throws CameraAccessException {
        manager.openCamera(cameraId, new CameraDevice.StateCallback() {
            @Override
            public void onOpened(CameraDevice device) {
                camera = device;
                if (!running) {
                    device.close();
                    return;
                }
                startSession(fpsRange);
            }

            @Override
            public void onDisconnected(CameraDevice device) {
                device.close();
                camera = null;
                if (running) sink.onError("Camera disconnected", null);
            }

            @Override
            public void onError(CameraDevice device, int error) {
                device.close();
                camera = null;
                if (running) sink.onError("Camera error " + error, null);
            }
        }, handler);
    }

    @SuppressWarnings("deprecation") // the List<Surface> overload is the one available on API 28
    private void startSession(Range<Integer> fpsRange) {
        try {
            camera.createCaptureSession(Collections.singletonList(reader.getSurface()),
                    new CameraCaptureSession.StateCallback() {
                        @Override
                        public void onConfigured(CameraCaptureSession s) {
                            session = s;
                            if (!running) return;
                            try {
                                CaptureRequest.Builder req =
                                        camera.createCaptureRequest(CameraDevice.TEMPLATE_RECORD);
                                req.addTarget(reader.getSurface());
                                req.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, fpsRange);
                                req.set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO);
                                req.set(CaptureRequest.CONTROL_AF_MODE,
                                        CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_VIDEO);
                                s.setRepeatingRequest(req.build(), null, handler);
                            } catch (Exception e) {
                                sink.onError("Could not start capture", e);
                            }
                        }

                        @Override
                        public void onConfigureFailed(CameraCaptureSession s) {
                            sink.onError("Camera session configuration failed", null);
                        }
                    }, handler);
        } catch (CameraAccessException e) {
            sink.onError("Could not create capture session", e);
        }
    }

    /** New camera frame: copy it into a free encoder input buffer, or skip it if none is free. */
    private void onImage(ImageReader r) {
        Image image = r.acquireLatestImage();
        if (image == null) return;
        try {
            if (!running || codec == null) return;
            Integer index = freeInputs.poll();
            if (index == null) {
                skippedCaptures.incrementAndGet();
                return;
            }
            ByteBuffer in = codec.getInputBuffer(index);
            int length = packYuv(image);
            in.clear();
            in.put(frameBuf, 0, length);
            codec.queueInputBuffer(index, 0, length, image.getTimestamp() / 1000, 0);
        } catch (IllegalStateException e) {
            Log.w(TAG, "queue input after release", e);
        } finally {
            image.close();
        }
    }

    /** Packs a YUV_420_888 image into {@link #frameBuf} in the encoder's layout; returns its size. */
    private int packYuv(Image image) {
        int w = size.getWidth();
        int h = size.getHeight();
        Image.Plane[] planes = image.getPlanes();
        copyPlane(planes[0], w, h, frameBuf, 0, stride, 1);
        int chromaOffset = stride * sliceHeight;
        int cw = w / 2;
        int ch = h / 2;
        if (colorFormat == NV12) {
            // Interleaved U/V, each chroma row is "stride" bytes wide.
            copyPlane(planes[1], cw, ch, frameBuf, chromaOffset, stride, 2);
            copyPlane(planes[2], cw, ch, frameBuf, chromaOffset + 1, stride, 2);
        } else {
            int chromaStride = stride / 2;
            copyPlane(planes[1], cw, ch, frameBuf, chromaOffset, chromaStride, 1);
            copyPlane(planes[2], cw, ch, frameBuf, chromaOffset + chromaStride * (sliceHeight / 2),
                    chromaStride, 1);
        }
        return chromaOffset + stride * sliceHeight / 2;
    }

    /** Copies one plane row by row, converting pixel stride from the camera's to {@code dstPixelStride}. */
    private void copyPlane(Image.Plane plane, int w, int h, byte[] dst, int dstOffset, int dstRowStride,
                           int dstPixelStride) {
        ByteBuffer src = plane.getBuffer();
        int srcRowStride = plane.getRowStride();
        int srcPixelStride = plane.getPixelStride();
        int rowLen = (w - 1) * srcPixelStride + 1;
        if (rowBuf == null || rowBuf.length < rowLen) rowBuf = new byte[Math.max(rowLen, srcRowStride)];
        int base = src.position();
        for (int y = 0; y < h; y++) {
            src.position(base + y * srcRowStride);
            int out = dstOffset + y * dstRowStride;
            if (srcPixelStride == 1 && dstPixelStride == 1) {
                src.get(dst, out, w);
                continue;
            }
            src.get(rowBuf, 0, rowLen);
            for (int x = 0, i = 0; x < w; x++, i += srcPixelStride) {
                dst[out + x * dstPixelStride] = rowBuf[i];
            }
        }
    }

    // ---- encoder ----

    private final MediaCodec.Callback codecCallback = new MediaCodec.Callback() {
        @Override
        public void onInputBufferAvailable(MediaCodec mc, int index) {
            freeInputs.add(index);
        }

        @Override
        public void onOutputBufferAvailable(MediaCodec mc, int index, MediaCodec.BufferInfo info) {
            if (!running) return;
            try {
                ByteBuffer buf = mc.getOutputBuffer(index);
                if (buf != null && info.size > 0) {
                    byte[] data = new byte[info.size];
                    buf.position(info.offset);
                    buf.limit(info.offset + info.size);
                    buf.get(data);
                    if ((info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) {
                        sawConfig = true;
                        sink.onCodecConfig(data, info.presentationTimeUs);
                    } else {
                        boolean key = (info.flags & MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0;
                        sink.onFrame(data, info.presentationTimeUs,
                                captureWallClockUs(info.presentationTimeUs), key);
                    }
                }
                mc.releaseOutputBuffer(index, false);
            } catch (IllegalStateException e) {
                Log.w(TAG, "output after release", e);
            }
        }

        @Override
        public void onOutputFormatChanged(MediaCodec mc, MediaFormat format) {
            // Some encoders only publish SPS/PPS in the output format, not as a config buffer.
            if (sawConfig || !format.containsKey("csd-0")) return;
            ByteArrayOutputStream csd = new ByteArrayOutputStream();
            for (String key : new String[] {"csd-0", "csd-1"}) {
                ByteBuffer b = format.getByteBuffer(key);
                if (b == null) continue;
                byte[] bytes = new byte[b.remaining()];
                b.duplicate().get(bytes);
                csd.write(bytes, 0, bytes.length);
            }
            sawConfig = true;
            sink.onCodecConfig(csd.toByteArray(), 0);
        }

        @Override
        public void onError(MediaCodec mc, MediaCodec.CodecException e) {
            if (running) sink.onError("Encoder error", e);
        }
    };

    /**
     * Converts the camera timestamp carried through the encoder (sensor clock) into wall-clock
     * time, so the phone and laptop can estimate capture-to-display latency. Falls back to
     * "now" if the timestamp is not in a recognisable clock.
     */
    private long captureWallClockUs(long ptsUs) {
        long nowWallUs = System.currentTimeMillis() * 1000;
        long nowMonoUs = (realtimeTimestamps ? SystemClock.elapsedRealtimeNanos() : System.nanoTime()) / 1000;
        long ageUs = nowMonoUs - ptsUs;
        return ageUs >= 0 && ageUs < 2_000_000 ? nowWallUs - ageUs : nowWallUs;
    }

    private static String pickBackCamera(CameraManager manager) throws CameraAccessException {
        String[] ids = manager.getCameraIdList();
        for (String id : ids) {
            Integer facing = manager.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING);
            if (facing != null && facing == CameraCharacteristics.LENS_FACING_BACK) return id;
        }
        if (ids.length == 0) throw new IllegalStateException("No camera found");
        return ids[0];
    }

    /** Prefers a fixed range [fps, fps]; otherwise the range whose upper bound is closest. */
    private static Range<Integer> pickFpsRange(CameraCharacteristics chars, int fps) {
        Range<Integer>[] ranges = chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES);
        if (ranges == null || ranges.length == 0) return new Range<>(fps, fps);
        Range<Integer> best = ranges[0];
        for (Range<Integer> r : ranges) {
            int dBest = Math.abs(best.getUpper() - fps);
            int d = Math.abs(r.getUpper() - fps);
            if (d < dBest || (d == dBest && r.getLower() > best.getLower())) best = r;
        }
        return best;
    }

    /**
     * Uses the requested size if both camera (YUV output) and encoder support it; otherwise
     * the largest supported size no bigger than requested, preferring the same aspect ratio.
     */
    private Size pickSize(CameraCharacteristics chars, MediaCodecInfo.CodecCapabilities caps) {
        StreamConfigurationMap map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
        MediaCodecInfo.VideoCapabilities video = caps.getVideoCapabilities();
        List<Size> candidates = new ArrayList<>();
        for (Size s : map.getOutputSizes(ImageFormat.YUV_420_888)) {
            if (s.getWidth() % 16 == 0 && s.getHeight() % 16 == 0
                    && video.isSizeSupported(s.getWidth(), s.getHeight())) {
                candidates.add(s);
            }
        }
        if (candidates.isEmpty()) throw new IllegalStateException("No size supported by camera and encoder");
        int reqArea = config.width * config.height;
        double reqAspect = (double) config.width / config.height;
        Size best = null;
        for (Size s : candidates) {
            if (s.getWidth() == config.width && s.getHeight() == config.height) return s;
            if (s.getWidth() * s.getHeight() > reqArea) continue;
            if (best == null || score(s, reqAspect) > score(best, reqAspect)) best = s;
        }
        if (best == null) {
            best = candidates.get(0);
            for (Size s : candidates) {
                if (s.getWidth() * s.getHeight() < best.getWidth() * best.getHeight()) best = s;
            }
        }
        return best;
    }

    private static double score(Size s, double reqAspect) {
        boolean sameAspect = Math.abs((double) s.getWidth() / s.getHeight() - reqAspect) < 0.01;
        return (sameAspect ? 1e9 : 0) + s.getWidth() * (double) s.getHeight();
    }
}
