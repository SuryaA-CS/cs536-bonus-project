package edu.purdue.cs536.sgstream.phone;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.TextView;

import java.io.IOException;
import java.util.Locale;

import edu.purdue.cs536.sgstream.protocol.Packet;
import edu.purdue.cs536.sgstream.protocol.Protocol;
import edu.purdue.cs536.sgstream.protocol.RateMeter;
import edu.purdue.cs536.sgstream.protocol.StreamInfo;

/**
 * Phone UI: the live video from the glasses (letterboxed to its aspect ratio) with a stats
 * overlay. The relay server lives as long as this activity.
 */
public class MainActivity extends Activity implements RelayServer.Listener, SurfaceHolder.Callback {
    private static final String TAG = "SGS.PhoneActivity";

    private final Handler ui = new Handler(Looper.getMainLooper());
    private FrameLayout root;
    private SurfaceView video;
    private TextView overlay;
    private TextView waiting;
    private RelayServer relay;
    private VideoDecoder decoder;
    private String startError;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        buildViews();

        decoder = new VideoDecoder(() -> {
            if (relay != null) relay.requestKeyFrame();
        });
        decoder.start();
        relay = new RelayServer(this);
        try {
            relay.start();
        } catch (IOException e) {
            Log.e(TAG, "relay start failed", e);
            startError = "Could not open ports " + Protocol.GLASS_INGEST_PORT + "/"
                    + Protocol.LAPTOP_RAW_PORT + "/" + Protocol.LAPTOP_FRAMED_PORT + ": " + e.getMessage();
        }
        ui.post(ticker);
    }

    @Override
    protected void onDestroy() {
        ui.removeCallbacks(ticker);
        relay.stop();
        decoder.stop();
        super.onDestroy();
    }

    @SuppressWarnings("deprecation") // getSystemWindowInset* is fine for simple padding
    private void buildViews() {
        root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);

        video = new SurfaceView(this);
        video.getHolder().addCallback(this);
        root.addView(video, new FrameLayout.LayoutParams(0, 0, Gravity.CENTER));

        waiting = new TextView(this);
        waiting.setTextColor(Color.LTGRAY);
        waiting.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        waiting.setGravity(Gravity.CENTER);
        waiting.setText("Waiting for the smart glasses...");
        root.addView(waiting, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        overlay = new TextView(this);
        overlay.setTextColor(Color.WHITE);
        overlay.setBackgroundColor(0x99000000);
        overlay.setTypeface(Typeface.MONOSPACE);
        overlay.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        root.addView(overlay, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.START));

        int pad = (int) (8 * getResources().getDisplayMetrics().density);
        overlay.setPadding(pad, pad, pad, pad);
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) overlay.getLayoutParams();
            lp.setMargins(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
                    insets.getSystemWindowInsetRight(), 0);
            overlay.setLayoutParams(lp);
            return insets;
        });
        root.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if (r - l != or - ol || b - t != ob - ot) fitVideo();
        });
        setContentView(root);
    }

    /** Sizes the SurfaceView to the largest rectangle with the stream's aspect ratio. */
    private void fitVideo() {
        StreamInfo info = relay == null ? null : relay.streamInfo();
        int w = root.getWidth();
        int h = root.getHeight();
        if (info == null || info.width == 0 || info.height == 0 || w == 0 || h == 0) return;
        double aspect = (double) info.width / info.height;
        int vw = w;
        int vh = (int) Math.round(w / aspect);
        if (vh > h) {
            vh = h;
            vw = (int) Math.round(h * aspect);
        }
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) video.getLayoutParams();
        if (lp.width != vw || lp.height != vh) {
            lp.width = vw;
            lp.height = vh;
            video.setLayoutParams(lp);
        }
    }

    // ---- RelayServer.Listener (background threads) ----

    @Override
    public void onStreamInfo(StreamInfo info) {
        decoder.setStreamInfo(info);
        ui.post(this::fitVideo);
    }

    @Override
    public void onConfig(byte[] csd) {
        decoder.setConfig(csd);
    }

    @Override
    public void onFrame(Packet frame) {
        decoder.submit(frame);
    }

    @Override
    public void onGlassesChanged(String address) {
        ui.post(() -> waiting.setText(address == null
                ? "Waiting for the smart glasses..." : "Glasses connected, waiting for video..."));
    }

    // ---- SurfaceHolder.Callback ----

    @Override
    public void surfaceCreated(SurfaceHolder holder) {
        decoder.setSurface(holder.getSurface());
    }

    @Override
    public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
    }

    @Override
    public void surfaceDestroyed(SurfaceHolder holder) {
        decoder.setSurface(null);
    }

    // ---- stats ----

    private final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            updateOverlay();
            ui.postDelayed(this, 1000);
        }
    };

    private void updateOverlay() {
        RateMeter.Rate in = relay.sampleIngest();
        RateMeter.Rate shown = decoder.sampleRendered();
        StringBuilder sb = new StringBuilder("SMART GLASS RELAY\n");
        if (startError != null) sb.append("ERROR: ").append(startError).append('\n');
        sb.append("phone IPs: ").append(String.join(", ", RelayServer.localAddresses())).append('\n');
        String glasses = relay.glassAddress();
        sb.append("glasses:   ").append(glasses == null ? "not connected" : glasses).append('\n');
        StreamInfo info = relay.streamInfo();
        if (glasses != null && info != null) sb.append("stream:    ").append(info).append('\n');
        sb.append(String.format(Locale.US, "in:        %.0f fps  %.0f kbps%n",
                in.perSecond, in.bitsPerSecond / 1000));
        if (!Double.isNaN(in.avgLatencyMs)) {
            sb.append(String.format(Locale.US, "latency:   %.0f ms capture->phone (clock-synced)%n",
                    in.avgLatencyMs));
        }
        sb.append(String.format(Locale.US, "shown:     %.0f fps%n", shown.perSecond));
        sb.append(String.format(Locale.US, "frames:    %d  (lost at glasses: %d)%n",
                relay.framesIn(), relay.seqGaps()));
        sb.append("laptop viewers: ").append(relay.clientCount())
                .append("  (ports ").append(Protocol.LAPTOP_RAW_PORT).append(" raw H.264, ")
                .append(Protocol.LAPTOP_FRAMED_PORT).append(" framed)");
        overlay.setText(sb);
        waiting.setVisibility(shown.perSecond > 0 ? TextView.GONE : TextView.VISIBLE);
    }
}
