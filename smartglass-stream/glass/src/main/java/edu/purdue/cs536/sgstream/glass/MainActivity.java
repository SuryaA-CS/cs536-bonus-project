package edu.purdue.cs536.sgstream.glass;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.WindowManager;
import android.widget.TextView;

import java.util.Locale;

import edu.purdue.cs536.sgstream.protocol.RateMeter;

/**
 * Glasses UI: a single status panel. Streaming starts automatically when the activity is
 * visible and stops when it is not, so it can be driven entirely from adb:
 * <pre>
 *   adb shell am start -n edu.purdue.cs536.sgstream.glass/.MainActivity [--es host PHONE_IP]
 *   adb shell am force-stop edu.purdue.cs536.sgstream.glass
 * </pre>
 */
public class MainActivity extends Activity {
    private static final String TAG = "SGS.GlassActivity";
    private static final int REQUEST_CAMERA = 1;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private TextView status;
    private GlassStreamer streamer;
    private boolean visible;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // The camera only runs while we are in the foreground, so never let the display sleep.
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        status = new TextView(this);
        status.setBackgroundColor(Color.BLACK); // black is transparent on the glasses
        status.setTextColor(Color.rgb(120, 255, 160));
        status.setTypeface(Typeface.MONOSPACE);
        status.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        status.setGravity(Gravity.CENTER_VERTICAL);
        int pad = (int) (24 * getResources().getDisplayMetrics().density);
        status.setPadding(pad, pad, pad, pad);
        setContentView(status);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        // "am start" with new extras while running: restart with the new settings.
        setIntent(intent);
        if (intent.getBooleanExtra("trace_stop", false)) {
            // Part C run finished: stop streaming so the trace files are closed cleanly.
            stopStreaming();
            return;
        }
        if (visible) {
            stopStreaming();
            startStreaming();
        }
    }

    @Override
    protected void onStart() {
        super.onStart();
        visible = true;
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            startStreaming();
        } else {
            status.setText("Camera permission needed");
            requestPermissions(new String[] {Manifest.permission.CAMERA}, REQUEST_CAMERA);
        }
    }

    @Override
    protected void onStop() {
        visible = false;
        stopStreaming();
        super.onStop();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        if (requestCode == REQUEST_CAMERA && results.length > 0
                && results[0] == PackageManager.PERMISSION_GRANTED && visible) {
            startStreaming();
        } else {
            status.setText("Camera permission denied.\nReinstall with: adb install -g glass-debug.apk");
        }
    }

    private void startStreaming() {
        if (streamer != null) return;
        RememberedPhone.applyIntent(this, getIntent()); // --es host / --ez forget_host
        StreamConfig config = StreamConfig.fromIntent(getIntent());
        streamer = new GlassStreamer(this, config, state -> ui.post(this::refresh));
        try {
            streamer.start();
        } catch (Exception e) {
            Log.e(TAG, "start failed", e);
            streamer.stop();
            streamer = null;
            status.setText("Could not start camera/encoder:\n" + e);
            return;
        }
        ui.post(ticker);
    }

    private void stopStreaming() {
        ui.removeCallbacks(ticker);
        if (streamer != null) {
            streamer.stop();
            streamer = null;
        }
    }

    /** Samples the send rate once per second; state changes in between reuse the last sample. */
    private final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            GlassStreamer s = streamer;
            if (s == null) return;
            lastRate = s.sampleSent();
            refresh();
            ui.postDelayed(this, 1000);
        }
    };

    private RateMeter.Rate lastRate;

    /** BONUS-PartD: the options in effect (only shown when one is on). */
    private static String partD(GlassStreamer s) {
        if (!s.adaptiveBitrate() && !s.ageDrops()) return "";
        StringBuilder b = new StringBuilder("\nPart D:");
        if (s.adaptiveBitrate()) b.append(String.format(Locale.US, " adaptive %d kbps", s.targetBitrate() / 1000));
        if (s.ageDrops()) b.append(String.format(Locale.US, "  age drops %d", s.droppedAge()));
        return b.toString();
    }

    private void refresh() {
        GlassStreamer s = streamer;
        if (s == null) return;
        double fps = lastRate == null ? 0 : lastRate.perSecond;
        double kbps = lastRate == null ? 0 : lastRate.bitsPerSecond / 1000;
        status.setText(String.format(Locale.US,
                "SMART GLASS STREAM\n\n%s\nphone: %s\nvideo: %s\nsent:  %.0f fps  %.0f kbps\nrtt:   %s%s\ndropped: %d (network)  %d (encoder busy)%s",
                s.state(), s.target(), s.resolution(), fps, kbps,
                s.rttMs() < 0 ? "-" : s.rttMs() + " ms", s.clockSynced() ? "  (clock synced)" : "",
                s.droppedFrames(), s.skippedCaptures(), partD(s)));
    }
}
