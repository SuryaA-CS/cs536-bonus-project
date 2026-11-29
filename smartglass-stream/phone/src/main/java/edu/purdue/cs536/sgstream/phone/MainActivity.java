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
import android.widget.LinearLayout;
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
    /** Part C: the Evaluation run being recorded (started by the laptop collector), or null. */
    private String evalRun;
    private LinearLayout evalBanner;
    /** BONUS-PartD switches (bottom left), remembered across launches. */
    private LinearLayout partDPanel;
    private android.widget.Switch abrSwitch;
    private android.widget.Switch ageSwitch;
    private static final String PREFS = "settings";
    private TextView evalLabel;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        buildViews();

        decoder = new VideoDecoder(() -> {
            if (relay != null) relay.requestKeyFrame();
        }, () -> relay == null ? null : relay.displayLog());
        decoder.start();
        recorder = new StreamRecorder(this, this::onRecordingFinished);
        relay = new RelayServer(this);
        android.content.SharedPreferences prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        relay.setOptions(prefs.getBoolean("adaptive_bitrate", false), prefs.getBoolean("age_drops", false));
        buildPartDPanel(prefs);
        try {
            relay.start();
        } catch (IOException e) {
            Log.e(TAG, "relay start failed", e);
            startError = "Could not open ports " + Protocol.GLASS_INGEST_PORT + "/"
                    + Protocol.LAPTOP_RAW_PORT + "/" + Protocol.LAPTOP_FRAMED_PORT + ": " + e.getMessage();
        }
        handleTraceExtras(getIntent());
        ui.post(ticker);
    }

    @Override
    protected void onNewIntent(android.content.Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleTraceExtras(intent);
    }

    /**
     * Part C experiments: {@code --es trace <label>} starts writing traces to
     * files/traces/&lt;label&gt;/ (pulled with "adb shell run-as"), {@code --ez trace_stop true} stops.
     * {@code --es eval_run <name>} also shows the Evaluation banner, whose "Stop recording" ends
     * the run ({@code --ez eval_stop true} does the same, for the collector).
     */
    private void handleTraceExtras(android.content.Intent intent) {
        if (intent == null) return;
        // BONUS-PartD: a run started by SA-ZL Evaluation brings its options; set the switches (which
        // send them to the glasses and remember them) before the trace starts.
        if (intent.getStringExtra("eval_run") != null) {
            if (intent.hasExtra("adaptive_bitrate")) abrSwitch.setChecked(intent.getBooleanExtra("adaptive_bitrate", false));
            if (intent.hasExtra("age_drops")) ageSwitch.setChecked(intent.getBooleanExtra("age_drops", false));
        }
        String run = intent.getStringExtra("eval_run");
        if (run != null && !run.isEmpty()) {
            evalRun = run;
            evalStartedMs = System.currentTimeMillis();
            evalLabel.setText("Evaluation \u201c" + run + "\u201d recording");
            evalBanner.setVisibility(android.view.View.VISIBLE);
        }
        if (intent.getBooleanExtra("eval_stop", false) && evalRun != null) stopEvaluation();
        if (intent.getBooleanExtra("trace_stop", false)) {
            relay.stopTrace();
            Log.i(TAG, "trace stopped");
        }
        String label = intent.getStringExtra("trace");
        if (label != null && !label.isEmpty()) {
            try {
                relay.startTrace(new java.io.File(getFilesDir(), "traces/" + label), label);
                Log.i(TAG, "tracing to traces/" + label);
            } catch (IOException e) {
                Log.e(TAG, "could not start trace", e);
            }
        }
    }

    /**
     * "Stop recording": stop tracing (after collecting the glasses' trace files over the stream),
     * then hand the run's files to the SA-ZL Evaluation app, which stores the run.
     */
    private void stopEvaluation() {
        String run = evalRun;
        if (run == null || stopping) return;
        stopping = true;
        evalLabel.setText("Evaluation \u201c" + run + "\u201d saving\u2026");
        long since = evalStartedMs;
        relay.stopTraceWithGlasses(4000, () -> { // background thread
            OwnLog.dump(new java.io.File(getFilesDir(), TraceFiles.ROOT + "/" + run + "/phone_logcat.txt"), since);
            ui.post(() -> handOver(run));
        });
    }

    private boolean stopping;
    private long evalStartedMs;

    private void handOver(String run) {
        stopping = false;
        evalRun = null;
        evalBanner.setVisibility(android.view.View.GONE);
        overlay.setTranslationY(0);
        java.io.File[] files = new java.io.File(getFilesDir(), TraceFiles.ROOT + "/" + run).listFiles();
        android.content.Intent i = new android.content.Intent("edu.purdue.cs536.eval.STOP")
                .setClassName("edu.purdue.cs536.eval", "edu.purdue.cs536.eval.MainActivity")
                .putExtra("kind", "video")
                .putExtra("run", run)
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK
                        | android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION);
        java.util.ArrayList<String> names = new java.util.ArrayList<>();
        android.content.ClipData clip = null;
        for (java.io.File f : files == null ? new java.io.File[0] : files) {
            android.net.Uri u = TraceFiles.uri(this, f);
            names.add(f.getName());
            if (clip == null) clip = android.content.ClipData.newRawUri(f.getName(), u);
            else clip.addItem(new android.content.ClipData.Item(u));
        }
        i.putStringArrayListExtra("files", names);
        if (clip != null) i.setClipData(clip);
        try {
            startActivity(i);
        } catch (android.content.ActivityNotFoundException e) {
            Toast.makeText(this, "SA-ZL Evaluation isn't installed; trace stopped", Toast.LENGTH_LONG).show();
        }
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

        // Part C: red bar while an Evaluation run records.
        evalBanner = new LinearLayout(this);
        evalBanner.setOrientation(LinearLayout.HORIZONTAL);
        evalBanner.setGravity(Gravity.CENTER_VERTICAL);
        evalBanner.setBackgroundColor(Color.rgb(200, 30, 30));
        evalBanner.setPadding(pad, pad / 2, pad, pad / 2);
        evalLabel = new TextView(this);
        evalLabel.setTextColor(Color.WHITE);
        evalLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        evalLabel.setTypeface(Typeface.DEFAULT_BOLD);
        evalBanner.addView(evalLabel, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        Button stopEval = new Button(this);
        stopEval.setText("Stop recording");
        stopEval.setAllCaps(false);
        stopEval.setOnClickListener(v -> stopEvaluation());
        evalBanner.addView(stopEval);
        evalBanner.setVisibility(android.view.View.GONE);
        root.addView(evalBanner, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP));
        // Keep the stats overlay visible below the banner.
        evalBanner.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> overlay.setTranslationY(
                evalBanner.getVisibility() == android.view.View.VISIBLE ? b - t : 0));

        root.setOnApplyWindowInsetsListener((v, insets) -> {
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) overlay.getLayoutParams();
            lp.setMargins(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
                    insets.getSystemWindowInsetRight(), 0);
            overlay.setLayoutParams(lp);
            FrameLayout.LayoutParams elp = (FrameLayout.LayoutParams) evalBanner.getLayoutParams();
            elp.topMargin = insets.getSystemWindowInsetTop();
            evalBanner.setLayoutParams(elp);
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

    /**
     * BONUS-PartD: "Adaptive Bitrate" and "Age-Based Drops" switches. The phone sends them to the
     * glasses when they connect and whenever one changes; set them before starting a stream (or an
     * evaluation run) so the whole stream uses them.
     */
    private void buildPartDPanel(android.content.SharedPreferences prefs) {
        float density = getResources().getDisplayMetrics().density;
        partDPanel = new LinearLayout(this);
        partDPanel.setOrientation(LinearLayout.VERTICAL);
        partDPanel.setBackgroundColor(0x99000000);
        int pad = (int) (8 * density);
        partDPanel.setPadding(pad, pad / 2, pad, pad / 2);
        android.widget.Switch abr = partDSwitch("Adaptive Bitrate", prefs.getBoolean("adaptive_bitrate", false));
        android.widget.Switch age = partDSwitch("Age-Based Drops", prefs.getBoolean("age_drops", false));
        abrSwitch = abr;
        ageSwitch = age;
        android.widget.CompoundButton.OnCheckedChangeListener changed = (b, on) -> {
            prefs.edit().putBoolean("adaptive_bitrate", abr.isChecked()).putBoolean("age_drops", age.isChecked()).apply();
            relay.setOptions(abr.isChecked(), age.isChecked());
            Log.i(TAG, "Part D options: " + relay.optionsText());
        };
        abr.setOnCheckedChangeListener(changed);
        age.setOnCheckedChangeListener(changed);
        partDPanel.addView(abr);
        partDPanel.addView(age);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.START);
        lp.setMargins((int) (8 * density), 0, 0, (int) (96 * density));
        root.addView(partDPanel, lp);
    }

    private android.widget.Switch partDSwitch(String text, boolean on) {
        android.widget.Switch sw = new android.widget.Switch(this);
        sw.setText(text);
        sw.setTextColor(Color.WHITE);
        sw.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        sw.setChecked(on);
        return sw;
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
        StringBuilder sb = new StringBuilder("SA-ZL VIDEO STREAM\n");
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
        sb.append("part D:    ").append(relay.optionsText().replace('_', ' ')).append('\n');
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
