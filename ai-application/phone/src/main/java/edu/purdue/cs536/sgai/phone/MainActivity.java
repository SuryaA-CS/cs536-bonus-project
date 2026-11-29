package edu.purdue.cs536.sgai.phone;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.text.InputType;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import edu.purdue.cs536.sgai.common.Link;

/**
 * Phone UI and controller. Screens:
 * <ul>
 *   <li><b>Home</b>: connection status, "Start new session", and a "Continue session
 *       &lt;date, time&gt;" button for every saved session.</li>
 *   <li><b>Live</b>: the running session; snaps from the glasses appear with their notes as
 *       they stream (the same notes stream to the glasses). "End session" returns home.</li>
 *   <li><b>Detail</b>: a saved session's photos and notes (read-only), shown when a session is
 *       picked while the glasses or Claude aren't connected.</li>
 * </ul>
 */
public class MainActivity extends Activity
        implements GlassesServer.Listener, NoteTaker.Listener, VoiceInput.Listener {
    private static final String TAG = "SGAI.PhoneActivity";
    private static final int OK_GREEN = Color.rgb(0, 140, 60);
    private static final int ERROR_RED = Color.rgb(200, 30, 30);

    private enum Claude { CONNECTING, CONNECTED, FAILED }

    private enum Screen { HOME, LIVE, DETAIL }

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService background = Executors.newSingleThreadExecutor();
    private final ExecutorService images = Executors.newSingleThreadExecutor();
    private final ClaudeAccount account = new ClaudeAccount();

    private SessionStore store;
    private NoteTaker noteTaker;
    private VoiceInput voiceInput;

    /** The voice request being recorded: its photo and words arrive separately. */
    private static final class PendingVoice {
        final int id;
        final long sessionId;
        SessionStore.Snap snap;
        String prompt; // null until transcribed

        PendingVoice(int id, long sessionId) {
            this.id = id;
            this.sessionId = sessionId;
        }
    }

    /*
     * Part C evaluation run, started by the laptop collector ("--es eval_run <name>"): the phone
     * traces the run (EvalRecorder), opens a session titled with the run name as soon as the
     * glasses and Claude are ready, and shows a red "Stop recording" bar. Stopping ends the
     * session, waits for the glasses' trace, and hands over to the SA-ZL Evaluation app, which has the
     * collector save the run.
     */
    private volatile EvalRecorder eval;
    private boolean evalSessionPending; // UI thread
    private boolean evalStopping; // UI thread
    private final java.util.Set<Long> evalSessions = java.util.Collections.synchronizedSet(new java.util.LinkedHashSet<>());
    private LinearLayout evalBanner;
    private TextView evalLabel;
    private Button evalStop;

    private final Object voiceLock = new Object();
    private PendingVoice pendingVoice; // guarded by voiceLock
    private GlassesServer server;
    private String serverError;
    private volatile String glassesDevice;
    private volatile String glassesAddress;
    private Claude claude = Claude.CONNECTING;
    private String claudeError;
    private boolean claudeRetryable;

    private Screen screen = Screen.HOME;
    private volatile long liveSessionId; // 0 = no session running
    private String liveTitle;
    /** Auto-snap: the glasses snap by themselves when they see something new (switch on the live screen). */
    private volatile boolean autoSnap = true;
    /** Glasses camera digital zoom (Link.ZOOM_LEVELS), remembered across launches. */
    private volatile double zoom = Link.DEFAULT_ZOOM;
    /** Claude model for new sessions (BONUS-PartD), remembered across launches. */
    private String claudeModel = ClaudeAccount.MODEL;
    /** Message threads on/off (BONUS-PartD), remembered across launches. */
    private boolean threadsOn;
    /** BONUS-PartD: the glasses compress photos before upload (switch on the home screen). */
    private volatile boolean compressOn;
    /** BONUS-PartD: the glasses reveal streaming notes smoothly (switch on the home screen). */
    private volatile boolean smoothOn;
    private static final String PREFS = "settings";
    private static final int REQUEST_MIC = 1;
    /** A voice request still unanswered after this long is abandoned (and the queue released). */
    private static final long VOICE_WATCHDOG_MS = Link.VOICE_MAX_MS + 15_000;
    private long detailSessionId;

    private FrameLayout container;
    private float dp;
    // Home
    private TextView glassesStatus;
    private TextView claudeStatus;
    private TextView homeMessage;
    private Button retryButton;
    private Button startButton;
    // Live
    private TextView liveStatus;
    private LinearLayout liveList;
    private ScrollView liveScroll;
    private final Map<Long, SnapRow> liveRows = new HashMap<>();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        dp = getResources().getDisplayMetrics().density;
        zoom = getSharedPreferences(PREFS, MODE_PRIVATE).getFloat("zoom", (float) Link.DEFAULT_ZOOM);
        claudeModel = ClaudeAccount.normalize(getSharedPreferences(PREFS, MODE_PRIVATE).getString("model", ClaudeAccount.MODEL));
        threadsOn = getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean("threads", false);
        compressOn = getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean("compress", false);
        smoothOn = getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean("smooth", false);
        applyPartDExtras(getIntent()); // a run started by SA-ZL Evaluation brings its Part D options
        container = new FrameLayout(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setFitsSystemWindows(true); // keep content clear of status/navigation bars
        root.addView(buildEvalBanner());
        root.addView(container, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(root);

        store = new SessionStore(this);
        background.execute(store::recoverInterrupted);
        noteTaker = new NoteTaker(store, account, this);
        noteTaker.setThreadsEnabled(threadsOn);
        server = new GlassesServer(this);
        try {
            server.start();
        } catch (IOException e) {
            Log.e(TAG, "server start failed", e);
            serverError = "Couldn't open port " + Link.CONTROL_PORT + ": " + e.getMessage();
        }
        showHome();
        connectToClaude();
        voiceInput = new VoiceInput(this, this);
        handleEvalIntent(getIntent());
        // The speech recognizer service expects the app asking it to hold the microphone permission.
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[] {android.Manifest.permission.RECORD_AUDIO}, REQUEST_MIC);
        }
    }

    @Override
    protected void onDestroy() {
        if (liveSessionId != 0) store.setEnded(liveSessionId, true);
        server.stop();
        noteTaker.shutdown();
        background.shutdownNow();
        images.shutdownNow();
        account.disconnect();
        voiceInput.shutdown();
        super.onDestroy();
    }

    @Override
    @SuppressWarnings("deprecation") // simple single-activity back navigation (targetSdk 35)
    public void onBackPressed() {
        switch (screen) {
            case LIVE:
                Toast.makeText(this, "Tap \"End session\" to stop the session.", Toast.LENGTH_SHORT).show();
                break;
            case DETAIL:
                showHome();
                break;
            default:
                super.onBackPressed();
        }
    }

    // ---- Claude ----

    private void connectToClaude() {
        String key = BuildConfig.ANTHROPIC_API_KEY;
        if (key.isEmpty()) {
            claude = Claude.FAILED;
            claudeRetryable = false;
            claudeError = "No API key was built into this app. Add anthropic.apiKey to "
                    + "ai-application/local.properties and rebuild.";
            refresh();
            return;
        }
        claude = Claude.CONNECTING;
        claudeError = null;
        refresh();
        String model = claudeModel;
        background.execute(() -> {
            ClaudeAccount.Result result = account.connect(key, model);
            ui.post(() -> {
                claude = result.ok ? Claude.CONNECTED : Claude.FAILED;
                claudeError = result.ok ? null : result.message;
                claudeRetryable = !result.keyRejected;
                refresh();
            });
        });
    }

    private boolean ready() {
        return glassesDevice != null && claude == Claude.CONNECTED;
    }

    // ---- sessions ----

    /** Asks for a title (pre-filled with the date), then starts the session. */
    private void startNewSession() {
        String suggested = "Lecture " + shortDateTime(System.currentTimeMillis());
        askForTitle("New session", suggested, "Start", title -> background.execute(() -> {
            long id = store.createSession(title, claudeModel);
            ui.post(() -> openLive(id, title));
        }));
    }

    private void renameSession(SessionStore.Session s) {
        askForTitle("Rename session", s.title, "Save", title -> background.execute(() -> {
            store.rename(s.id, title);
            ui.post(this::showHome);
        }));
    }

    private void deleteSession(SessionStore.Session s) {
        new AlertDialog.Builder(this)
                .setTitle("Delete \"" + s.title + "\"?")
                .setMessage("Its " + s.snaps + (s.snaps == 1 ? " photo and its notes" : " photos and all their notes")
                        + " will be permanently deleted from this phone.")
                .setPositiveButton("Delete", (d, w) -> background.execute(() -> {
                    store.deleteSession(s.id);
                    ui.post(this::showHome);
                }))
                .setNegativeButton("Cancel", null)
                .show();
    }

    private interface TitleCallback {
        void onTitle(String title);
    }

    private void askForTitle(String heading, String initial, String action, TitleCallback onDone) {
        EditText field = new EditText(this);
        field.setText(initial);
        field.setSingleLine(true);
        field.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        field.setSelectAllOnFocus(true);
        FrameLayout box = new FrameLayout(this);
        int pad = (int) (20 * dp);
        box.setPadding(pad, (int) (8 * dp), pad, 0);
        box.addView(field);
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(heading)
                .setView(box)
                .setPositiveButton(action, (d, w) -> {
                    String t = field.getText().toString().trim();
                    onDone.onTitle(t.isEmpty() ? initial : t);
                })
                .setNegativeButton("Cancel", null)
                .create();
        dialog.getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE);
        dialog.show();
        field.requestFocus();
    }

    private void continueSession(SessionStore.Session s) {
        if (!ready()) {
            Toast.makeText(this, "Connect the glasses first (and Claude must be connected).", Toast.LENGTH_SHORT).show();
            return;
        }
        background.execute(() -> store.setEnded(s.id, false));
        openLive(s.id, s.title);
    }

    private void openLive(long sessionId, String title) {
        liveSessionId = sessionId;
        if (eval != null) evalSessions.add(sessionId);
        liveTitle = title;
        JSONObject session = sessionMessage(true, title);
        server.setSticky(Link.TYPE_SESSION, session);
        server.send(session);
        showLive();
        // Continuing: show earlier snaps here, and the session's notes page on the glasses.
        background.execute(() -> {
            List<SessionStore.Snap> snaps = store.listSnaps(sessionId);
            ui.post(() -> {
                for (SessionStore.Snap s : snaps) liveRow(s).bind(s);
                scrollLiveToEnd();
            });
            sendHistory(sessionId);
        });
    }

    private JSONObject sessionMessage(boolean active, String title) {
        EvalRecorder e = eval;
        return json("type", Link.TYPE_SESSION, "active", active, "title", title, "auto", autoSnap, "zoom", zoom,
                "compress", compressOn, "smooth", smoothOn, "eval", active && e != null ? e.run : "");
    }

    private void setAutoSnap(boolean on) {
        autoSnap = on;
        resendSession();
    }

    private void setZoom(double z) {
        zoom = z;
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putFloat("zoom", (float) z).apply();
        resendSession();
    }

    /** Pushes a settings change to the glasses during a live session. */
    private void resendSession() {
        if (liveSessionId == 0) return;
        JSONObject session = sessionMessage(true, liveTitle);
        server.setSticky(Link.TYPE_SESSION, session);
        server.send(session);
    }

    private void endSession() {
        long id = liveSessionId;
        liveSessionId = 0;
        cancelVoice("session ended");
        JSONObject session = sessionMessage(false, "");
        server.setSticky(Link.TYPE_SESSION, session);
        server.send(session); // the glasses clear the notes
        int pending = noteTaker.queued();
        if (pending > 0) {
            Toast.makeText(this, pending + " queued snap(s) will still be saved.", Toast.LENGTH_LONG).show();
        }
        background.execute(() -> {
            // A session with no snaps has nothing to continue; don't list it.
            if (!store.deleteIfEmpty(id)) store.setEnded(id, true);
            ui.post(this::showHome);
        });
    }

    // ---- Part C evaluation ----

    @Override
    protected void onNewIntent(android.content.Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (applyPartDExtras(intent)) connectToClaude(); // the run chose another model
        if (screen == Screen.HOME) showHome(); // the switches show the run's options
        handleEvalIntent(intent);
    }

    /**
     * BONUS-PartD: SA-ZL Evaluation sends the run's options with it (extras {@code model},
     * {@code threads}, {@code compress}, {@code smooth}); they're applied and remembered before
     * the run starts, as if set with the home screen's switches. Returns true if the model
     * changed (the caller then re-checks the key against it, unless Claude isn't connected yet).
     */
    private boolean applyPartDExtras(android.content.Intent intent) {
        if (intent == null || intent.getStringExtra("eval_run") == null) return false;
        android.content.SharedPreferences.Editor prefs = getSharedPreferences(PREFS, MODE_PRIVATE).edit();
        boolean modelChanged = false;
        if (intent.hasExtra("model")) {
            String m = ClaudeAccount.normalize(intent.getStringExtra("model"));
            modelChanged = !m.equals(claudeModel);
            claudeModel = m;
            prefs.putString("model", m);
        }
        if (intent.hasExtra("threads")) {
            threadsOn = intent.getBooleanExtra("threads", false);
            if (noteTaker != null) noteTaker.setThreadsEnabled(threadsOn);
            prefs.putBoolean("threads", threadsOn);
        }
        if (intent.hasExtra("compress")) {
            compressOn = intent.getBooleanExtra("compress", false);
            prefs.putBoolean("compress", compressOn);
        }
        if (intent.hasExtra("smooth")) {
            smoothOn = intent.getBooleanExtra("smooth", false);
            prefs.putBoolean("smooth", smoothOn);
        }
        prefs.apply();
        Log.i(TAG, "Part D options from the evaluation run: model=" + claudeModel + " threads=" + threadsOn
                + " compress=" + compressOn + " smooth=" + smoothOn);
        return modelChanged;
    }

    /** From the laptop collector: {@code --es eval_run <name>} starts a run, {@code --ez eval_stop true} stops it. */
    private void handleEvalIntent(android.content.Intent intent) {
        if (intent == null) return;
        String run = intent.getStringExtra("eval_run");
        if (run != null && !run.isEmpty() && (eval == null || !eval.run.equals(run))) {
            intent.removeExtra("eval_run"); // not again on rotation/recreation
            startEval(run);
        }
        if (intent.getBooleanExtra("eval_stop", false)) {
            intent.removeExtra("eval_stop");
            stopEval();
        }
    }

    private void startEval(String run) {
        if (eval != null) finishEval(false);
        if (liveSessionId != 0) endSession(); // a run gets a fresh session
        try {
            eval = new EvalRecorder(this, run);
        } catch (IOException e) {
            Log.e(TAG, "evaluation run " + run + " not started", e);
            Toast.makeText(this, "Couldn't start the evaluation trace: " + e.getMessage(), Toast.LENGTH_LONG).show();
            return;
        }
        evalSessions.clear();
        evalSessionPending = true;
        evalStopping = false;
        eval.event("trace_start", 0, run);
        eval.event("settings", 0, "model=" + claudeModel + " threads=" + (threadsOn ? "on" : "off")
                + " compress=" + (compressOn ? "on" : "off") + " smooth=" + (smoothOn ? "on" : "off"));
        Log.i(TAG, "evaluation run " + run + ": started");
        renderEvalBanner();
        maybeStartEvalSession();
    }

    /** Opens the run's session once the glasses and Claude are ready. */
    private void maybeStartEvalSession() {
        EvalRecorder e = eval;
        if (e == null || !evalSessionPending || !ready() || liveSessionId != 0) return;
        evalSessionPending = false;
        background.execute(() -> {
            long id = store.createSession(e.run, claudeModel);
            ui.post(() -> {
                if (eval == e) openLive(id, e.run);
            });
        });
        renderEvalBanner();
    }

    /** "Stop recording": end the session, wait briefly for the glasses' trace, then hand over. */
    private void stopEval() {
        EvalRecorder e = eval;
        if (e == null || evalStopping) return;
        evalStopping = true;
        evalSessionPending = false;
        renderEvalBanner();
        if (liveSessionId != 0) endSession(); // the glasses send their trace when the session ends
        long deadline = System.currentTimeMillis() + 4000;
        Runnable waitForGlasses = new Runnable() {
            @Override
            public void run() {
                if (!e.glassesTraceReceived() && glassesDevice != null && System.currentTimeMillis() < deadline) {
                    ui.postDelayed(this, 200);
                    return;
                }
                finishEval(true);
            }
        };
        ui.postDelayed(waitForGlasses, 300);
    }

    private void finishEval(boolean handOver) {
        EvalRecorder e = eval;
        if (e == null) return;
        eval = null;
        evalStopping = false;
        renderEvalBanner();
        java.util.Set<Long> sessions = new java.util.LinkedHashSet<>(evalSessions);
        background.execute(() -> {
            e.finish(store, sessions);
            OwnLog.dump(new java.io.File(e.dir, "phone_logcat.txt"), e.startedMs);
            Log.i(TAG, "evaluation run " + e.run + ": saved on the phone (glasses trace "
                    + (e.glassesTraceReceived() ? "received" : "missing") + ")");
            if (handOver) ui.post(() -> openEvaluationApp(e.run));
        });
    }

    /** Hands the run's files (files/eval/<run>/) to the SA-ZL Evaluation app, which stores the run. */
    private void openEvaluationApp(String run) {
        android.content.Intent i = new android.content.Intent("edu.purdue.cs536.eval.STOP")
                .setClassName("edu.purdue.cs536.eval", "edu.purdue.cs536.eval.MainActivity")
                .putExtra("kind", "ai")
                .putExtra("run", run)
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK
                        | android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION);
        java.io.File[] files = new java.io.File(getFilesDir(), TraceFiles.ROOT + "/" + run).listFiles();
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
        } catch (android.content.ActivityNotFoundException ex) {
            Toast.makeText(this, "SA-ZL Evaluation isn't installed; the run is saved on the phone", Toast.LENGTH_LONG).show();
        }
    }

    private void evalEvent(String name, int seq, String detail) {
        EvalRecorder e = eval;
        if (e != null) e.event(name, seq, detail);
    }

    private View buildEvalBanner() {
        evalBanner = new LinearLayout(this);
        evalBanner.setOrientation(LinearLayout.HORIZONTAL);
        evalBanner.setGravity(Gravity.CENTER_VERTICAL);
        evalBanner.setBackgroundColor(ERROR_RED);
        int pad = (int) (10 * dp);
        evalBanner.setPadding(pad, pad / 2, pad, pad / 2);
        evalLabel = new TextView(this);
        evalLabel.setTextColor(Color.WHITE);
        evalLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        evalLabel.setTypeface(Typeface.DEFAULT_BOLD);
        evalBanner.addView(evalLabel, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        evalStop = new Button(this);
        evalStop.setText("Stop recording");
        evalStop.setAllCaps(false);
        evalStop.setOnClickListener(v -> stopEval());
        evalBanner.addView(evalStop);
        evalBanner.setVisibility(View.GONE);
        return evalBanner;
    }

    private void renderEvalBanner() {
        EvalRecorder e = eval;
        evalBanner.setVisibility(e == null ? View.GONE : View.VISIBLE);
        if (e == null) return;
        String state = evalStopping ? "saving…" : evalSessionPending ? "waiting for the glasses and Claude…" : "recording";
        evalLabel.setText("Evaluation \u201c" + e.run + "\u201d " + state);
        evalStop.setEnabled(!evalStopping);
    }

    // ---- GlassesServer.Listener (background threads) ----

    @Override
    public void onGlassesChanged(String device, String address) {
        glassesDevice = device;
        glassesAddress = address;
        if (device == null) {
            // Lost the glasses mid-request: transcribe what was heard and answer it if the photo arrived.
            PendingVoice p;
            synchronized (voiceLock) {
                p = pendingVoice;
            }
            if (p != null) voiceInput.end(p.id);
        }
        long live = liveSessionId;
        if (device != null && live != 0) background.execute(() -> sendHistory(live)); // reconnected mid-session
        ui.post(this::refresh);
    }

    @Override
    public void onGlassesMessage(JSONObject msg) {
        String type = msg.optString("type");
        if (Link.TYPE_VOICE.equals(type)) {
            onVoiceMessage(msg);
            return;
        }
        if (Link.TYPE_EVAL_TRACE.equals(type)) {
            EvalRecorder e = eval;
            if (e != null && e.run.equals(msg.optString("run"))) e.glassesTrace(msg);
            return;
        }
        if (!Link.TYPE_SNAP.equals(type)) {
            Log.w(TAG, "unknown message from glasses: " + type);
            return;
        }
        long sessionId = liveSessionId;
        int id = msg.optInt("id");
        if (sessionId == 0) {
            server.send(json("type", Link.TYPE_NOTES, "op", Link.NOTES_ERROR, "snap", 0,
                    "text", "No session running. Start one on your phone."));
            return;
        }
        try {
            byte[] jpeg = Base64.decode(msg.optString("jpeg"), Base64.DEFAULT);
            int voiceId = msg.optInt("voice", 0);
            if (voiceId != 0) {
                onVoicePhoto(sessionId, voiceId, jpeg);
                return;
            }
            SessionStore.Snap snap = noteTaker.submit(sessionId, jpeg, msg.optBoolean("auto", false));
            Log.i(TAG, "snap " + id + " from glasses -> session " + sessionId + " snap " + snap.seq
                    + " (" + jpeg.length + " bytes)");
            evalEvent("snap_received", snap.seq, snap.trigger + " " + jpeg.length);
            server.send(json("type", Link.TYPE_SNAP_RECEIVED, "id", id, "snap", snap.seq, "queued", noteTaker.queued()));
            ui.post(() -> {
                if (snap.sessionId == liveSessionId) {
                    liveRow(snap).bind(snap);
                    scrollLiveToEnd();
                }
            });
        } catch (IOException | IllegalArgumentException e) {
            Log.e(TAG, "could not save snap", e);
            server.send(json("type", Link.TYPE_NOTES, "op", Link.NOTES_ERROR, "snap", 0,
                    "text", "The phone couldn't save that photo."));
        }
    }

    // ---- voice requests ----

    /*
     * A right-temple long-press on the glasses starts a voice request: the glasses send "start",
     * the photo taken at the press, and their microphone audio until the user stops talking.
     * VoiceInput transcribes the audio as it arrives. Once both the photo and the final words
     * are in, they go to Claude ahead of any queued snaps; the note-taker queue is held
     * meanwhile so this reply is the next note.
     */

    /** Server thread. */
    private void onVoiceMessage(JSONObject msg) {
        int id = msg.optInt("id");
        switch (msg.optString("op")) {
            case Link.VOICE_START: {
                long sessionId = liveSessionId;
                String problem = sessionId == 0 ? "No session running. Start one on your phone."
                        : !VoiceInput.supported(this) ? "Voice needs speech recognition (Android 13+) on the phone."
                        : null;
                if (problem != null) {
                    server.send(json("type", Link.TYPE_VOICE, "op", Link.VOICE_FAILED, "id", id, "text", problem));
                    return;
                }
                PendingVoice previous;
                synchronized (voiceLock) {
                    previous = pendingVoice;
                    pendingVoice = new PendingVoice(id, sessionId);
                }
                if (previous != null) abandon(previous, "replaced by a new request");
                noteTaker.hold(true);
                voiceInput.start(id);
                Log.i(TAG, "voice " + id + ": recording");
                evalEvent("voice_start", 0, "voice " + id);
                ui.postDelayed(() -> {
                    synchronized (voiceLock) {
                        if (pendingVoice == null || pendingVoice.id != id) return;
                    }
                    cancelVoice("timed out");
                }, VOICE_WATCHDOG_MS);
                ui.post(this::renderLiveStatus);
                break;
            }
            case Link.VOICE_AUDIO:
                voiceInput.audio(id, Base64.decode(msg.optString("pcm"), Base64.DEFAULT));
                break;
            case Link.VOICE_STOP:
                Log.i(TAG, "voice " + id + ": recording stopped (" + msg.optString("reason") + ")");
                evalEvent("voice_stop", 0, "voice " + id + " " + msg.optString("reason"));
                voiceInput.end(id);
                break;
            case Link.VOICE_CANCEL:
                cancelVoice("cancelled on the glasses");
                break;
            default:
                Log.w(TAG, "unknown voice op " + msg.optString("op"));
        }
    }

    /** Server thread: the photo taken at the long-press. */
    private void onVoicePhoto(long sessionId, int voiceId, byte[] jpeg) throws IOException {
        SessionStore.Snap snap = noteTaker.addVoiceSnap(sessionId, jpeg);
        boolean ours;
        synchronized (voiceLock) {
            ours = pendingVoice != null && pendingVoice.id == voiceId;
            if (ours) pendingVoice.snap = snap;
        }
        if (!ours) { // the request was already cancelled
            store.skipSnap(snap, "Voice request cancelled");
            return;
        }
        Log.i(TAG, "voice " + voiceId + ": photo -> snap " + snap.seq + " (" + jpeg.length + " bytes)");
        evalEvent("snap_received", snap.seq, "voice " + jpeg.length);
        ui.post(() -> {
            if (snap.sessionId == liveSessionId) {
                liveRow(snap).bind(snap);
                scrollLiveToEnd();
            }
        });
        submitVoiceIfReady();
    }

    @Override
    public void onVoicePartial(int id, String text) {
        server.send(json("type", Link.TYPE_VOICE, "op", Link.VOICE_PARTIAL, "id", id, "text", text));
    }

    @Override
    public void onVoiceResult(int id, String text) {
        evalEvent("voice_transcribed", 0, "voice " + id + " " + text.length() + " chars");
        Log.i(TAG, "voice " + id + ": heard \"" + text + "\"");
        synchronized (voiceLock) {
            if (pendingVoice == null || pendingVoice.id != id) return;
            pendingVoice.prompt = text;
        }
        background.execute(this::submitVoiceIfReady);
    }

    /** Once a voice request has both its photo and its words: send it to Claude (or drop it). */
    private void submitVoiceIfReady() {
        PendingVoice p;
        synchronized (voiceLock) {
            p = pendingVoice;
            if (p == null || p.snap == null || p.prompt == null) return;
            pendingVoice = null;
        }
        if (p.prompt.isEmpty()) {
            store.skipSnap(p.snap, "Didn't catch the question");
            server.send(json("type", Link.TYPE_VOICE, "op", Link.VOICE_FAILED, "id", p.id,
                    "text", "Didn't catch that. Long-press to try again."));
        } else {
            noteTaker.submitVoice(p.snap, p.prompt);
            evalEvent("voice_submitted", p.snap.seq, "");
            server.send(json("type", Link.TYPE_VOICE, "op", Link.VOICE_FINAL, "id", p.id,
                    "text", p.prompt, "snap", p.snap.seq));
        }
        noteTaker.hold(false);
        updateRow(p.snap, null);
    }

    /** Drops the voice request being recorded, if any. */
    private void cancelVoice(String reason) {
        PendingVoice p;
        synchronized (voiceLock) {
            p = pendingVoice;
            pendingVoice = null;
        }
        if (p == null) return;
        abandon(p, reason);
        server.send(json("type", Link.TYPE_VOICE, "op", Link.VOICE_FAILED, "id", p.id, "text", "Voice request " + reason + "."));
        noteTaker.hold(false);
    }

    private void abandon(PendingVoice p, String reason) {
        Log.i(TAG, "voice " + p.id + ": " + reason);
        voiceInput.cancel(p.id);
        if (p.snap != null) {
            background.execute(() -> {
                store.skipSnap(p.snap, "Voice request " + reason);
                updateRow(p.snap, null);
            });
        }
    }

    // ---- NoteTaker.Listener (note-taker thread) ----

    /*
     * The glasses show the whole session as one notes page. Streaming text goes out as deltas;
     * a full "history" is sent when a session opens and whenever the glasses reconnect. The
     * phone keeps its own copy of the notes being streamed, and both deltas and history are
     * sent under one lock, so a reconnect mid-stream neither loses nor duplicates text.
     */
    private final Object glassesNotesLock = new Object();
    private SessionStore.Snap streamingSnap; // guarded by glassesNotesLock
    private final StringBuilder streamingText = new StringBuilder(); // guarded by glassesNotesLock

    @Override
    public void onSlideChecked(SessionStore.Snap snap, boolean sentToClaude, String message) {
        evalEvent("slide_checked", snap.seq, (snap.kind == null ? "" : snap.kind) + (sentToClaude ? " sent" : " skipped"));
        if (snap.sessionId == liveSessionId) {
            server.send(json("type", Link.TYPE_SNAP_RESULT, "snap", snap.seq, "kind", snap.kind,
                    "ref", snap.refSeq, "message", message));
        }
        updateRow(snap, null);
    }

    @Override
    public void onNotesStart(SessionStore.Snap snap, int queued) {
        evalEvent("notes_start", snap.seq, "");
        synchronized (glassesNotesLock) {
            streamingSnap = snap;
            streamingText.setLength(0);
            if (snap.sessionId == liveSessionId) {
                server.send(json("type", Link.TYPE_NOTES, "op", Link.NOTES_START, "snap", snap.seq, "queued", queued,
                        "prompt", snap.prompt));
            }
        }
        updateRow(snap, "writing\u2026");
    }

    @Override
    public void onNotesDelta(SessionStore.Snap snap, String text) {
        synchronized (glassesNotesLock) {
            if (streamingText.length() == 0 && !text.trim().isEmpty()) evalEvent("first_delta", snap.seq, "");
            streamingText.append(text);
            if (snap.sessionId == liveSessionId) {
                server.send(json("type", Link.TYPE_NOTES, "op", Link.NOTES_DELTA, "snap", snap.seq, "text", text));
            }
        }
        updateRow(snap, "writing\u2026");
    }

    @Override
    public void onNotesDone(SessionStore.Snap snap) {
        evalEvent("notes_done", snap.seq, "");
        synchronized (glassesNotesLock) {
            streamingSnap = null;
            if (snap.sessionId == liveSessionId) {
                server.send(json("type", Link.TYPE_NOTES, "op", Link.NOTES_DONE, "snap", snap.seq));
            }
        }
        updateRow(snap, null);
    }

    @Override
    public void onNotesError(SessionStore.Snap snap, String message) {
        evalEvent("notes_error", snap.seq, message);
        synchronized (glassesNotesLock) {
            streamingSnap = null;
            if (snap.sessionId == liveSessionId) {
                server.send(json("type", Link.TYPE_NOTES, "op", Link.NOTES_ERROR, "snap", snap.seq, "text", message));
            }
        }
        updateRow(snap, null);
    }

    /** Sends the session's whole notes page to the glasses. Background thread. */
    private void sendHistory(long sessionId) {
        synchronized (glassesNotesLock) {
            if (sessionId != liveSessionId) return;
            JSONArray items = new JSONArray();
            for (SessionStore.Snap s : store.listSnaps(sessionId)) {
                String text;
                String status;
                if (streamingSnap != null && streamingSnap.id == s.id) {
                    text = streamingText.toString();
                    status = "streaming";
                } else if (SessionStore.DONE.equals(s.status)) {
                    text = s.notes;
                    status = "done";
                } else if (SessionStore.ERROR.equals(s.status)) {
                    text = s.notes;
                    status = s.error == null ? "error" : s.error;
                } else {
                    continue; // queued, not started yet
                }
                items.put(json("snap", s.seq, "text", text == null ? "" : text, "status", status, "prompt", s.prompt));
            }
            server.send(json("type", Link.TYPE_NOTES, "op", Link.NOTES_HISTORY, "items", items));
        }
    }

    private void updateRow(SessionStore.Snap snap, String activity) {
        String notes = snap.notes;
        ui.post(() -> {
            if (screen != Screen.LIVE || snap.sessionId != liveSessionId) return;
            SnapRow row = liveRow(snap);
            row.bind(snap);
            if (activity != null) row.label.setText(row.label.getText() + " · " + activity);
            if (notes != null && !notes.isEmpty()) {
                CharSequence asked = snap.prompt == null || snap.prompt.isEmpty() ? "" : "“" + snap.prompt + "”\n\n";
                row.notes.setText(android.text.TextUtils.concat(asked, MarkdownSpans.render(notes, row.notes.getPaint(), dp)));
            }
            scrollLiveToEnd();
            renderLiveStatus();
        });
    }

    // ---- screens ----

    private void refresh() {
        maybeStartEvalSession();
        if (screen == Screen.HOME) renderHome();
        if (screen == Screen.LIVE) renderLiveStatus();
        // Mirror the connection state on the glasses.
        if (claude == Claude.CONNECTED) {
            server.setState(Link.AUTH_SIGNED_IN, "");
        } else {
            server.setState(Link.AUTH_SIGNED_OUT, claude == Claude.CONNECTING
                    ? "Connecting to Claude…" : "Couldn't connect to Claude. See your phone.");
        }
    }

    private void showHome() {
        screen = Screen.HOME;
        LinearLayout col = column();
        col.addView(title("SA-ZL AI Notes"));
        glassesStatus = label(14, Typeface.NORMAL);
        claudeStatus = label(14, Typeface.NORMAL);
        col.addView(glassesStatus);
        col.addView(claudeStatus);
        col.addView(spacer(16));
        homeMessage = label(16, Typeface.NORMAL);
        col.addView(homeMessage);
        retryButton = button("Retry", v -> connectToClaude());
        col.addView(retryButton);
        col.addView(spacer(16));
        startButton = bigButton("Start new session", v -> startNewSession());
        col.addView(startButton);
        col.addView(claudeSettings());
        LinearLayout sessions = new LinearLayout(this);
        sessions.setOrientation(LinearLayout.VERTICAL);
        col.addView(sessions);
        setScreen(scroll(col));
        renderHome();
        loadSessionButtons(sessions);
    }

    /** One "Continue session <date, time>" button per saved session, newest first. */
    private void loadSessionButtons(LinearLayout into) {
        background.execute(() -> {
            List<SessionStore.Session> list = store.listSessions();
            ui.post(() -> {
                if (screen != Screen.HOME) return;
                into.removeAllViews();
                if (!list.isEmpty()) {
                    TextView heading = label(14, Typeface.BOLD);
                    heading.setText("Continue a session");
                    heading.setTextColor(Color.DKGRAY);
                    heading.setPadding(0, (int) (16 * dp), 0, (int) (4 * dp));
                    into.addView(heading);
                }
                for (SessionStore.Session s : list) into.addView(sessionRow(s));
            });
        });
    }

    /** "Continue <title>" button plus a menu button (view notes, rename, delete). */
    private View sessionRow(SessionStore.Session s) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        Button cont = bigButton("Continue \u201c" + s.title + "\u201d\n" + shortDateTime(s.createdAt)
                + "  \u00b7  " + s.snaps + (s.snaps == 1 ? " snap" : " snaps")
                + "  \u00b7  " + ClaudeAccount.shortName(s.model), v -> pickSession(s));
        cont.setAllCaps(false);
        row.addView(cont, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        Button more = button("\u22ee", null);
        more.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22);
        more.setContentDescription("Session options");
        more.setOnClickListener(v -> {
            PopupMenu menu = new PopupMenu(this, v);
            menu.getMenu().add("View notes").setOnMenuItemClickListener(i -> {
                showDetail(s.id);
                return true;
            });
            menu.getMenu().add("Rename").setOnMenuItemClickListener(i -> {
                renameSession(s);
                return true;
            });
            menu.getMenu().add("Delete").setOnMenuItemClickListener(i -> {
                deleteSession(s);
                return true;
            });
            menu.show();
        });
        row.addView(more, new LinearLayout.LayoutParams((int) (56 * dp), (int) (60 * dp)));
        return row;
    }

    /** Continues the session if everything is connected; otherwise shows its saved notes. */
    private void pickSession(SessionStore.Session s) {
        if (ready()) {
            continueSession(s);
        } else {
            showDetail(s.id);
        }
    }

    private void renderHome() {
        boolean connected = glassesDevice != null;
        glassesStatus.setText(connected
                ? "Glasses: connected (" + glassesDevice + ", " + glassesAddress + ")"
                : "Glasses: not connected");
        glassesStatus.setTextColor(connected ? OK_GREEN : Color.GRAY);
        switch (claude) {
            case CONNECTING:
                claudeStatus.setText("Claude: connecting…");
                claudeStatus.setTextColor(Color.GRAY);
                break;
            case CONNECTED:
                claudeStatus.setText("Claude: connected (" + account.modelName() + ", key "
                        + ClaudeAccount.mask(BuildConfig.ANTHROPIC_API_KEY) + ")");
                claudeStatus.setTextColor(OK_GREEN);
                break;
            case FAILED:
                claudeStatus.setText("Claude: not connected");
                claudeStatus.setTextColor(ERROR_RED);
                break;
        }
        StringBuilder m = new StringBuilder();
        if (!connected) {
            m.append("Open SA-ZL AI Notes on your glasses. They must be on the same Wi-Fi network as ")
                    .append("this phone, or on this phone's hotspot.");
            List<String> ips = GlassesServer.localAddresses();
            m.append("\nThis phone: ").append(ips.isEmpty() ? "no Wi-Fi or hotspot network" : String.join(", ", ips));
        }
        if (claude == Claude.FAILED) m.append(m.length() > 0 ? "\n\n" : "").append(claudeError);
        if (serverError != null) m.append("\n\nERROR: ").append(serverError);
        homeMessage.setText(m);
        homeMessage.setVisibility(m.length() > 0 ? View.VISIBLE : View.GONE);
        retryButton.setVisibility(claude == Claude.FAILED && claudeRetryable ? View.VISIBLE : View.GONE);
        startButton.setEnabled(ready());
    }

    /**
     * BONUS-PartD: the model new sessions use (Opus 5.5 / Sonnet 5.5), message threads on/off and
     * Compress on/off, to compare their latency. A session keeps its model; threads apply to every
     * request; Compress applies from the next session started or continued.
     */
    private View claudeSettings() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(0, (int) (12 * dp), 0, 0);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        TextView label = label(14, Typeface.NORMAL);
        label.setText("Claude model (new sessions)");
        row.addView(label, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        android.widget.RadioGroup group = new android.widget.RadioGroup(this);
        group.setOrientation(LinearLayout.HORIZONTAL);
        for (String m : new String[] {ClaudeAccount.OPUS, ClaudeAccount.SONNET}) {
            android.widget.RadioButton b = new android.widget.RadioButton(this);
            b.setText(ClaudeAccount.shortName(m));
            b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
            b.setId(View.generateViewId());
            group.addView(b);
            if (m.equals(claudeModel)) b.setChecked(true);
            b.setOnCheckedChangeListener((v, checked) -> {
                if (checked) setClaudeModel(m);
            });
        }
        row.addView(group);
        box.addView(row);
        android.widget.Switch threads = new android.widget.Switch(this);
        threads.setText("Message threads: send only the new photo to Claude each time");
        threads.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        threads.setChecked(threadsOn);
        threads.setOnCheckedChangeListener((b, on) -> setThreads(on));
        box.addView(threads);
        android.widget.Switch compress = new android.widget.Switch(this);
        compress.setText("Compress: the glasses shrink each photo before uploading it");
        compress.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        compress.setChecked(compressOn);
        compress.setOnCheckedChangeListener((b, on) -> setCompress(on));
        box.addView(compress);
        android.widget.Switch smooth = new android.widget.Switch(this);
        smooth.setText("Smooth text: the glasses reveal streaming notes smoothly, word by word");
        smooth.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        smooth.setChecked(smoothOn);
        smooth.setOnCheckedChangeListener((b, on) -> setSmooth(on));
        box.addView(smooth);
        return box;
    }

    private void setClaudeModel(String model) {
        model = ClaudeAccount.normalize(model);
        if (model.equals(claudeModel)) return;
        claudeModel = model;
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString("model", model).apply();
        connectToClaude(); // checks the key can use the newly chosen model
    }

    /** Applies from the next session (the glasses get it with the session message). */
    private void setCompress(boolean on) {
        compressOn = on;
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean("compress", on).apply();
    }

    /** Applies from the next session (the glasses get it with the session message). */
    private void setSmooth(boolean on) {
        smoothOn = on;
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean("smooth", on).apply();
    }

    private void setThreads(boolean on) {
        threadsOn = on;
        noteTaker.setThreadsEnabled(on);
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean("threads", on).apply();
    }

    /** "Zoom  1x 1.5x 2x 2.5x": the glasses camera's centre crop. */
    private View zoomRow() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(android.view.Gravity.CENTER_VERTICAL);
        TextView label = label(14, Typeface.NORMAL);
        label.setText("Camera zoom");
        row.addView(label, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        android.widget.RadioGroup group = new android.widget.RadioGroup(this);
        group.setOrientation(LinearLayout.HORIZONTAL);
        for (double z : Link.ZOOM_LEVELS) {
            android.widget.RadioButton b = new android.widget.RadioButton(this);
            b.setText((z == Math.rint(z) ? String.valueOf((int) z) : String.valueOf(z)) + "\u00d7");
            b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
            b.setId(View.generateViewId());
            group.addView(b);
            if (Math.abs(z - zoom) < 0.01) b.setChecked(true);
            b.setOnCheckedChangeListener((v, checked) -> {
                if (checked) setZoom(z);
            });
        }
        row.addView(group);
        return row;
    }

    private void showLive() {
        screen = Screen.LIVE;
        liveRows.clear();
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (16 * dp);
        col.setPadding(pad, pad, pad, pad);
        col.addView(title(liveTitle));
        TextView settings = label(13, Typeface.NORMAL);
        settings.setTextColor(Color.GRAY);
        settings.setText("Claude " + ClaudeAccount.shortName(claudeModel) + "  \u00b7  threads " + (threadsOn ? "on" : "off")
                + "  \u00b7  compress " + (compressOn ? "on" : "off") + "  \u00b7  smooth " + (smoothOn ? "on" : "off"));
        long sid = liveSessionId;
        background.execute(() -> {
            String m = store.sessionModel(sid); // a continued session keeps its own model
            ui.post(() -> settings.setText("Claude " + ClaudeAccount.shortName(m) + "  \u00b7  threads " + (threadsOn ? "on" : "off")
                    + "  \u00b7  compress " + (compressOn ? "on" : "off") + "  \u00b7  smooth " + (smoothOn ? "on" : "off")));
        });
        col.addView(settings);
        liveStatus = label(14, Typeface.NORMAL);
        col.addView(liveStatus);
        android.widget.Switch auto = new android.widget.Switch(this);
        auto.setText("Auto-snap: the glasses snap new slides by themselves");
        auto.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        auto.setChecked(autoSnap);
        auto.setOnCheckedChangeListener((b, on) -> setAutoSnap(on));
        col.addView(auto);
        col.addView(zoomRow());
        liveList = new LinearLayout(this);
        liveList.setOrientation(LinearLayout.VERTICAL);
        liveScroll = new ScrollView(this);
        liveScroll.addView(liveList);
        col.addView(liveScroll, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        Button end = bigButton("End session", v -> endSession());
        end.setTextColor(ERROR_RED);
        col.addView(end);
        setScreen(col);
        renderLiveStatus();
    }

    private void renderLiveStatus() {
        if (screen != Screen.LIVE) return;
        String s;
        if (glassesDevice == null) {
            s = "Glasses disconnected, reconnecting…";
            liveStatus.setTextColor(ERROR_RED);
        } else {
            int q = noteTaker.queued();
            boolean listening;
            synchronized (voiceLock) {
                listening = pendingVoice != null;
            }
            s = listening ? "Listening to your question…"
                    : liveRows.isEmpty() ? "Tap the side of your glasses to snap a slide; long-press the right side to ask by voice."
                    : "Tap the glasses to snap the next slide; long-press the right side to ask by voice.";
            if (q > 0) s += "  (" + q + " queued)";
            liveStatus.setTextColor(Color.GRAY);
        }
        liveStatus.setText(s);
    }

    private SnapRow liveRow(SessionStore.Snap snap) {
        SnapRow row = liveRows.get(snap.id);
        if (row == null) {
            row = new SnapRow(snap);
            liveRows.put(snap.id, row);
            liveList.addView(row.view);
        }
        return row;
    }

    private void scrollLiveToEnd() {
        if (liveScroll != null) liveScroll.post(() -> liveScroll.fullScroll(View.FOCUS_DOWN));
    }

    private void showDetail(long sessionId) {
        screen = Screen.DETAIL;
        detailSessionId = sessionId;
        LinearLayout col = column();
        setScreen(scroll(col));
        background.execute(() -> {
            SessionStore.Session s = store.getSession(sessionId);
            List<SessionStore.Snap> snaps = store.listSnaps(sessionId);
            ui.post(() -> {
                if (screen != Screen.DETAIL || detailSessionId != sessionId || s == null) return;
                col.addView(title(s.title));
                TextView sub = label(13, Typeface.NORMAL);
                sub.setText(dateTime(s.createdAt) + "  ·  " + s.snaps + (s.snaps == 1 ? " snap" : " snaps")
                        + "  ·  " + String.format(Locale.US, "%,d tokens in, %,d out", s.inputTokens, s.outputTokens)
                        + "  ·  " + ClaudeAccount.shortName(s.model));
                sub.setTextColor(Color.DKGRAY);
                col.addView(sub);
                Button cont = bigButton("Continue this session", v -> continueSession(s));
                cont.setEnabled(ready() && liveSessionId == 0);
                col.addView(cont);
                if (!ready()) {
                    TextView why = label(13, Typeface.NORMAL);
                    why.setText("To continue, connect the glasses (and Claude).");
                    why.setTextColor(Color.GRAY);
                    col.addView(why);
                }
                col.addView(spacer(8));
                if (snaps.isEmpty()) {
                    TextView none = label(15, Typeface.NORMAL);
                    none.setText("No snaps in this session.");
                    col.addView(none);
                }
                for (SessionStore.Snap snap : snaps) col.addView(new SnapRow(snap).view);
            });
        });
    }

    /** One photo and its notes. */
    private final class SnapRow {
        final LinearLayout view;
        final ImageView photo;
        final TextView label;
        final TextView notes;

        SnapRow(SessionStore.Snap snap) {
            view = new LinearLayout(MainActivity.this);
            view.setOrientation(LinearLayout.HORIZONTAL);
            int pad = (int) (8 * dp);
            view.setPadding(0, pad, 0, pad);
            photo = new ImageView(MainActivity.this);
            photo.setScaleType(ImageView.ScaleType.FIT_START);
            photo.setAdjustViewBounds(true);
            LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams((int) (110 * dp),
                    LinearLayout.LayoutParams.WRAP_CONTENT);
            plp.rightMargin = (int) (10 * dp);
            view.addView(photo, plp);
            LinearLayout text = new LinearLayout(MainActivity.this);
            text.setOrientation(LinearLayout.VERTICAL);
            label = label(12, Typeface.BOLD);
            label.setTextColor(Color.DKGRAY);
            notes = label(14, Typeface.NORMAL);
            text.addView(label);
            text.addView(notes);
            view.addView(text, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            loadThumbnail(snap.imagePath, photo);
            bind(snap);
        }

        void bind(SessionStore.Snap s) {
            StringBuilder l = new StringBuilder("Snap " + s.seq + "  ·  " + time(s.createdAt));
            if ("auto".equals(s.trigger)) l.append("  ·  auto");
            if ("voice".equals(s.trigger)) l.append("  ·  voice");
            if ("UPDATED".equals(s.kind)) l.append("  ·  update to snap ").append(s.refSeq);
            if (SessionStore.DONE.equals(s.status) && s.totalMs > 0) {
                l.append(String.format(Locale.US, "  ·  %.1f s", s.totalMs / 1000.0));
            }
            label.setText(l);
            boolean skipped = SessionStore.SKIPPED.equals(s.status);
            view.setAlpha(skipped ? 0.5f : 1f);
            CharSequence asked = s.prompt == null || s.prompt.isEmpty() ? "" : "“" + s.prompt + "”\n\n";
            if ("voice".equals(s.trigger) && s.prompt == null && SessionStore.PENDING.equals(s.status)) {
                notes.setText("Listening…");
                notes.setTextColor(Color.GRAY);
            } else if (skipped) {
                notes.setText("Skipped: " + skipReason(s));
                notes.setTextColor(Color.GRAY);
            } else if (SessionStore.ERROR.equals(s.status)) {
                String partial = s.notes == null || s.notes.isEmpty() ? "" : s.notes + "\n\n";
                notes.setText(partial + "⚠ " + s.error);
                notes.setTextColor(ERROR_RED);
            } else if (s.notes == null || s.notes.isEmpty()) {
                notes.setText(!SessionStore.PENDING.equals(s.status) ? asked
                        : s.kind == null && !"voice".equals(s.trigger) ? "Checking the slide…" : asked + "Waiting for Claude…");
                notes.setTextColor(Color.BLACK);
            } else {
                // Claude writes the notes in Markdown; show it styled like on the glasses.
                notes.setText(android.text.TextUtils.concat(asked, MarkdownSpans.render(s.notes, notes.getPaint(), dp)));
                notes.setTextColor(Color.BLACK);
            }
        }
    }

    private static String skipReason(SessionStore.Snap s) {
        if ("SAME".equals(s.kind)) return "same slide as snap " + s.refSeq;
        if ("BACK".equals(s.kind)) return "back to snap " + s.refSeq + " (already noted)";
        if ("NO_SLIDE".equals(s.kind)) return "no slide in view";
        if ("voice".equals(s.trigger)) return s.error == null ? "voice request not heard" : s.error;
        if (s.outputTokens > 0) return "Claude found nothing new";
        return "not new material";
    }

    private void loadThumbnail(String path, ImageView into) {
        images.execute(() -> {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inSampleSize = 4; // 1440x1080 -> 360x270
            Bitmap bmp = BitmapFactory.decodeFile(path, o);
            if (bmp != null) ui.post(() -> into.setImageBitmap(bmp));
        });
    }

    // ---- view helpers ----

    private void setScreen(View v) {
        container.removeAllViews();
        container.addView(v, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
    }

    private LinearLayout column() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (20 * dp);
        l.setPadding(pad, pad, pad, pad);
        return l;
    }

    private ScrollView scroll(View content) {
        ScrollView s = new ScrollView(this);
        s.addView(content);
        return s;
    }

    private TextView title(String text) {
        TextView t = label(24, Typeface.BOLD);
        t.setText(text);
        return t;
    }

    private TextView label(int sp, int style) {
        TextView t = new TextView(this);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTypeface(Typeface.DEFAULT, style);
        t.setPadding(0, (int) (3 * dp), 0, (int) (3 * dp));
        return t;
    }

    private Button button(String text, View.OnClickListener onClick) {
        Button b = new Button(this);
        b.setText(text);
        b.setOnClickListener(onClick);
        return b;
    }

    private Button bigButton(String text, View.OnClickListener onClick) {
        Button b = button(text, onClick);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        b.setMinHeight((int) (60 * dp));
        b.setGravity(Gravity.CENTER);
        return b;
    }

    private View spacer(int heightDp) {
        View v = new View(this);
        v.setLayoutParams(new LinearLayout.LayoutParams(1, (int) (heightDp * dp)));
        return v;
    }

    private static String dateTime(long ms) {
        return new SimpleDateFormat("EEE, MMM d yyyy, HH:mm", Locale.US).format(new Date(ms));
    }

    private static String shortDateTime(long ms) {
        return new SimpleDateFormat("MMM d, h:mm a", Locale.US).format(new Date(ms));
    }

    private static String time(long ms) {
        return new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date(ms));
    }

    /** Builds a JSONObject from alternating keys and values. */
    private static JSONObject json(Object... kv) {
        JSONObject o = new JSONObject();
        try {
            for (int i = 0; i < kv.length; i += 2) o.put((String) kv[i], kv[i + 1]);
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
        return o;
    }
}
