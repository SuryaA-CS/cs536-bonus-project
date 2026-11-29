package edu.purdue.cs536.sgai.glass;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.SystemClock;
import android.util.Log;

import java.io.ByteArrayOutputStream;

/**
 * BONUS-PartD "Compress": shrinks a snapped photo before it is uploaded to the phone, so it
 * spends less time on the glasses-to-phone Wi-Fi link (and the phone sends Claude less too).
 *
 * <p>The photo is scaled so its long edge is at most {@link #MAX_EDGE} px (from up to 1568 px)
 * and re-encoded as JPEG at quality {@link #QUALITY} (from 85). Slide text stays readable at
 * that size; the time spent compressing on the glasses is traced so it can be weighed against
 * the upload time saved.
 */
final class PhotoCompressor {
    private static final String TAG = "SGAI.Compress";
    static final int MAX_EDGE = 1024;
    static final int QUALITY = 70;

    static final class Result {
        final byte[] jpeg;
        final int width;
        final int height;
        final long ms;

        Result(byte[] jpeg, int width, int height, long ms) {
            this.jpeg = jpeg;
            this.width = width;
            this.height = height;
            this.ms = ms;
        }
    }

    private PhotoCompressor() {
    }

    /** The compressed photo, or the original if compressing fails or wouldn't make it smaller. */
    static Result compress(byte[] jpeg, int width, int height) {
        long start = SystemClock.elapsedRealtime();
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length, bounds);
            int w = bounds.outWidth > 0 ? bounds.outWidth : width;
            int h = bounds.outHeight > 0 ? bounds.outHeight : height;
            // Decode at a power-of-two reduction that stays at or above the target, then scale.
            int sample = 1;
            while (Math.max(w, h) / (sample * 2) >= MAX_EDGE) sample *= 2;
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = sample;
            Bitmap decoded = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length, opts);
            if (decoded == null) return new Result(jpeg, width, height, SystemClock.elapsedRealtime() - start);
            Bitmap scaled = decoded;
            int longEdge = Math.max(decoded.getWidth(), decoded.getHeight());
            if (longEdge > MAX_EDGE) {
                float f = MAX_EDGE / (float) longEdge;
                scaled = Bitmap.createScaledBitmap(decoded, Math.round(decoded.getWidth() * f),
                        Math.round(decoded.getHeight() * f), true);
                if (scaled != decoded) decoded.recycle();
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream(jpeg.length / 2);
            scaled.compress(Bitmap.CompressFormat.JPEG, QUALITY, out);
            Result r = new Result(out.toByteArray(), scaled.getWidth(), scaled.getHeight(),
                    SystemClock.elapsedRealtime() - start);
            scaled.recycle();
            if (r.jpeg.length >= jpeg.length) return new Result(jpeg, width, height, r.ms);
            return r;
        } catch (RuntimeException | OutOfMemoryError e) {
            Log.w(TAG, "compression failed; sending the original", e);
            return new Result(jpeg, width, height, SystemClock.elapsedRealtime() - start);
        }
    }
}
