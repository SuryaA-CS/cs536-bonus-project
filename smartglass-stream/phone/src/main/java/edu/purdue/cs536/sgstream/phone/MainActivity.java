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
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.IOException;
import java.util.Locale;

import edu.purdue.cs536.sgstream.protocol.Packet;
import edu.purdue.cs536.sgstream.protocol.Protocol;
import edu.purdue.cs536.sgstream.protocol.RateMeter;
import edu.purdue.cs536.sgstream.protocol.StreamInfo;

/**
 * Phone UI: the live video from the glasses (letterboxed to its aspect ratio) with a stats
 * overlay and a button to record up to one minute of the stream. The relay server lives as
 * long as this activity.
 */
public class MainActivity extends Activity implements RelayServer.Listener, SurfaceHolder.Callback {
    private static final String TAG = "SGS.PhoneActivity";
    /** Stop even if the stream stalls and the recording never reaches 60 s of video. */
    private static final long RECORD_WALL_LIMIT_MS = StreamRecorder.MAX_DURATION_US / 1000 + 5000;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private FrameLayout root;
    private SurfaceView video;
    private TextView overlay;
    private TextView waiting;
    private Button recordButton;
    private RelayServer relay;
    private VideoDecoder decoder;
    private StreamRecorder recorder;
    private long recordStartedMs;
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
        recorder = new StreamRecorder(this, this::onRecordingFinished);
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
        recorder.stop(); // saves a partial recording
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

        float density = getResources().getDisplayMetrics().density;
        int pad = (int) (8 * density);
        overlay.setPadding(pad, pad, pad, pad);

        recordButton = new Button(this);
        recordButton.setAllCaps(false);
        recordButton.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        recordButton.setOnClickListener(v -> toggleRecording());
        root.addView(recordButton, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL));
        updateRecordButton();

        root.setOnApplyWindowInsetsListener((v, insets) -> {
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) overlay.getLayoutParams();
            lp.setMargins(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
                    insets.getSystemWindowInsetRight(), 0);
            overlay.setLayoutParams(lp);
            FrameLayout.LayoutParams blp = (FrameLayout.LayoutParams) recordButton.getLayoutParams();
            blp.bottomMargin = insets.getSystemWindowInsetBottom() + (int) (24 * density);
            recordButton.setLayoutParams(blp);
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

    // ---- recording ----

    private void toggleRecording() {
        if (recorder.isActive()) {
            recorder.stop();
        } else {
            StreamInfo info = relay.streamInfo();
            Packet config = relay.config();
            if (relay.glassAddress() == null || info == null || config == null) {
                Toast.makeText(this, "No stream from the glasses yet", Toast.LENGTH_SHORT).show();
                return;
            }
            recordStartedMs = System.currentTimeMillis();
            recorder.start(info, config.payload);
            relay.requestKeyFrame(); // the recording starts at the next key frame
        }
        updateRecordButton();
    }

    /** Called on the recorder thread when a recording ends (time limit, Stop, or disconnect). */
    private void onRecordingFinished(String savedAs, String error, double seconds) {
        ui.post(() -> {
            updateRecordButton();
            String msg = savedAs != null
                    ? String.format(Locale.US, "Saved %.0f s video to %s", seconds, savedAs)
                    : "Recording failed: " + error;
            Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
        });
    }

    private void updateRecordButton() {
        if (recorder != null && recorder.isActive()) {
            recordButton.setText(String.format(Locale.US, "\u25A0  Stop recording  %d / %d s",
                    (int) recorder.recordedSeconds(), StreamRecorder.MAX_DURATION_US / 1_000_000));
            recordButton.setTextColor(Color.RED);
        } else {
            recordButton.setText("\u25CF  Record 1 min");
            recordButton.setTextColor(Color.BLACK);
        }
        recordButton.setEnabled(relay != null && relay.glassAddress() != null && relay.config() != null
                || recorder != null && recorder.isActive());
    }

    // ---- RelayServer.Listener (background threads) ----

    @Override
    public void onStreamInfo(StreamInfo info) {
        // The stream's size may have changed; end the recording rather than mix formats.
        recorder.stop();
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
        recorder.onFrame(frame);
    }

    @Override
    public void onGlassesChanged(String address) {
        if (address == null) recorder.stop(); // glasses gone: save what we have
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
        if (recorder.isActive() && System.currentTimeMillis() - recordStartedMs > RECORD_WALL_LIMIT_MS) {
            recorder.stop();
        }
        updateRecordButton();
    }
}
