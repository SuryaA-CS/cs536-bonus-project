package edu.purdue.cs536.eval;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.util.TypedValue;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Pattern;

/**
 * Part C "SA-ZL Evaluation" app: records evaluation runs of the video streaming app (SA-ZL Video Stream) and
 * the AI application (SA-ZL AI Notes) and stores them on the phone. No laptop is needed while
 * recording; partC/scripts/pull_runs.sh later copies the runs to the laptop and computes the
 * metrics.
 *
 * <p>Flow: Home (two buttons) → a kind's page → "Start New Run" → name → Submit. This app opens
 * the app under test with tracing on; it shows a red "Stop recording" bar. Tapping it hands the
 * run's trace files back here (action {@code edu.purdue.cs536.eval.STOP}, with read grants on
 * the files, the apps' own logs included); AI runs then ask for notes.
 */
public class MainActivity extends Activity {
    static final String ACTION_STOP = "edu.purdue.cs536.eval.STOP";
    private static final Pattern RUN_NAME = Pattern.compile("[A-Za-z0-9._-]{1,64}");
    private static final int OK_GREEN = Color.rgb(0, 130, 60);
    private static final int ERROR_RED = Color.rgb(200, 30, 30);
    /** "Stop the active run": how long to wait for the app under test to hand the run back. */
    private static final long ABORT_WAIT_MS = 10_000;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private RunStore store;
    private float dp;
    private FrameLayout container;

    /** null = home; "video" or "ai" = that kind's page. */
    private String kind;
    private boolean busy;
    private String message = "";
    private int messageColor = Color.DKGRAY;
    private Runnable abortTimeout;

    private TextView status;
    private TextView pageMessage;
    private ProgressBar progress;
    private Button startButton;
    private Button abortButton;
    private LinearLayout runList;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        dp = getResources().getDisplayMetrics().density;
        store = new RunStore(this);
        container = new FrameLayout(this);
        container.setFitsSystemWindows(true);
        setContentView(container);
        RunStore.Active a = store.active();
        if (a != null) showKind(a.kind); else showHome();
        handleIntent(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIntent(intent);
    }

    @Override
    protected void onResume() {
        super.onResume();
        render();
    }

    @Override
    protected void onDestroy() {
        io.shutdown(); // let a save in progress finish
        super.onDestroy();
    }

    @Override
    @SuppressWarnings("deprecation") // simple single-activity back navigation
    public void onBackPressed() {
        if (kind != null && !busy) {
            showHome();
        } else if (kind == null) {
            super.onBackPressed();
        }
    }

    // ---- starting and stopping runs ----

    private void startRun(String name, JSONObject partD) {
        String k = kind;
        if (store.active() != null) {
            setMessage("Run “" + store.active().name + "” is still recording; stop it first.", ERROR_RED);
            return;
        }
        if (store.exists(k, name)) {
            setMessage("A run named “" + name + "” is already saved on this phone; pick another name.", ERROR_RED);
            return;
        }
        Intent launch = new Intent().addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra("eval_run", name);
        PartDOptions.addExtras(launch, k, partD); // BONUS-PartD: the run's options
        if ("video".equals(k)) {
            launch.setClassName("edu.purdue.cs536.sgstream.phone", "edu.purdue.cs536.sgstream.phone.MainActivity")
                    .putExtra("trace", name);
        } else {
            launch.setClassName("edu.purdue.cs536.sgai.phone", "edu.purdue.cs536.sgai.phone.MainActivity");
        }
        try {
            store.start(k, name, partD);
        } catch (Exception e) {
            setMessage("Couldn't create the run: " + e.getMessage(), ERROR_RED);
            return;
        }
        try {
            startActivity(launch);
        } catch (android.content.ActivityNotFoundException e) {
            store.clearActive();
            deleteRun(k, name);
            setMessage(("video".equals(k) ? "SA-ZL Video Stream" : "SA-ZL AI Notes") + " isn't installed on this phone.", ERROR_RED);
            return;
        }
        setMessage("Recording “" + name + "”. " + ("video".equals(k)
                ? "Open SA-ZL Video Stream on the glasses too. Stop with the red bar in SA-ZL Video Stream."
                : "SA-ZL AI Notes opens a session named “" + name + "” once the glasses and Claude are "
                  + "connected. Stop with the red bar in SA-ZL AI Notes."), OK_GREEN);
    }

    /** "Stop recording" in the app under test: store the files it handed over. */
    private void handleIntent(Intent intent) {
        if (intent == null || !ACTION_STOP.equals(intent.getAction())) return;
        String k = intent.getStringExtra("kind");
        String name = intent.getStringExtra("run");
        intent.setAction(null); // handle once
        RunStore.Active run = store.active();
        if (k == null || name == null || run == null || !run.name.equals(name) || !run.kind.equals(k)) {
            if (name != null) setMessage("“" + name + "” isn't the active run; ignored.", ERROR_RED);
            return;
        }
        List<Uri> uris = new ArrayList<>();
        ClipData clip = intent.getClipData();
        for (int i = 0; clip != null && i < clip.getItemCount(); i++) {
            if (clip.getItemAt(i).getUri() != null) uris.add(clip.getItemAt(i).getUri());
        }
        ArrayList<String> names = intent.getStringArrayListExtra("files");
        finishRun(run, uris, names == null ? new ArrayList<>() : names, null);
    }

    /** Copies the handed-over files (now: the read grant is short-lived), saves logcat, writes meta.json. */
    private void finishRun(RunStore.Active run, List<Uri> uris, List<String> names, String extraWarning) {
        cancelAbortTimeout();
        showKind(run.kind);
        setBusy(true, "Saving “" + run.name + "” on the phone…", Color.DKGRAY);
        io.execute(() -> {
            List<String> warnings = new ArrayList<>();
            if (extraWarning != null) warnings.add(extraWarning);
            List<String> copied = store.copyHandedOver(run.kind, run.name, uris, names, warnings);
            if (copied.isEmpty()) warnings.add("no trace files were handed over");
            JSONObject meta = store.finish(run, copied, warnings);
            ui.post(() -> {
                StringBuilder b = new StringBuilder("Saved “" + run.name + "” on the phone ("
                        + copied.size() + " files).\n• " + meta.optString("headline"));
                for (String w : warnings) b.append("\n⚠ ").append(w);
                b.append("\nCopy it to the laptop later with partC/scripts/pull_runs.sh.");
                boolean failed = meta.optString("headline").startsWith("FAILED");
                setBusy(false, b.toString(), warnings.isEmpty() && !failed ? OK_GREEN : ERROR_RED);
                if ("ai".equals(run.kind)) askForNotes(run.kind, run.name);
                loadRuns();
            });
        });
    }

    /**
     * Fallback stop: asks the app under test to stop (it then hands the run back as usual); if
     * nothing comes back within {@link #ABORT_WAIT_MS}, closes the run without its trace files.
     */
    private void abortRun() {
        RunStore.Active run = store.active();
        if (run == null) return;
        setBusy(true, "Asking " + appName(run.kind) + " to stop the run…", Color.DKGRAY);
        Intent stop = new Intent().addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra("eval_stop", true)
                .setClassName(pkg(run.kind), pkg(run.kind) + ".MainActivity");
        try {
            startActivity(stop);
        } catch (android.content.ActivityNotFoundException ignored) {
            // not installed: the timeout closes the run
        }
        abortTimeout = () -> {
            abortTimeout = null;
            RunStore.Active still = store.active();
            if (still != null && still.name.equals(run.name)) {
                finishRun(still, new ArrayList<>(), new ArrayList<>(),
                        appName(run.kind) + " didn't hand the run back; saved without its trace files");
            }
        };
        ui.postDelayed(abortTimeout, ABORT_WAIT_MS);
    }

    private void cancelAbortTimeout() {
        if (abortTimeout != null) ui.removeCallbacks(abortTimeout);
        abortTimeout = null;
    }

    private void deleteRun(String k, String name) {
        java.io.File d = store.dir(k, name);
        java.io.File[] files = d.listFiles();
        if (files != null) for (java.io.File f : files) //noinspection ResultOfMethodCallIgnored
            f.delete();
        //noinspection ResultOfMethodCallIgnored
        d.delete();
    }

    private static String pkg(String k) {
        return "video".equals(k) ? "edu.purdue.cs536.sgstream.phone" : "edu.purdue.cs536.sgai.phone";
    }

    private static String appName(String k) {
        return "video".equals(k) ? "SA-ZL Video Stream" : "SA-ZL AI Notes";
    }

    // ---- dialogs ----

    private void askForName() {
        EditText field = new EditText(this);
        field.setSingleLine(true);
        field.setHint("e.g. pal3.0-lawson-01");
        field.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        TextView hint = new TextView(this);
        hint.setText("Letters, digits, . _ - (it becomes the folder name on the laptop).");
        hint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (20 * dp);
        box.setPadding(pad, (int) (8 * dp), pad, 0);
        box.addView(field);
        box.addView(hint);
        // BONUS-PartD: the options the app under test runs with (defaults: the last ones used).
        PartDOptions options = new PartDOptions(this, kind);
        box.addView(options.view());
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("Name this run")
                .setView(box)
                .setPositiveButton("Submit", null) // set below so a bad name keeps the dialog open
                .setNegativeButton("Cancel", null)
                .create();
        dialog.setOnShowListener(d -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String name = field.getText().toString().trim();
            if (!RUN_NAME.matcher(name).matches()) {
                field.setError("Use letters, digits, . _ - only");
                return;
            }
            dialog.dismiss();
            startRun(name, options.chosen());
        }));
        dialog.getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE);
        dialog.show();
        field.requestFocus();
    }

    private void askForNotes(String k, String name) {
        EditText field = new EditText(this);
        field.setHint("Where, which network, anything unusual…");
        field.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        field.setMinLines(4);
        field.setGravity(android.view.Gravity.TOP);
        FrameLayout box = new FrameLayout(this);
        int pad = (int) (20 * dp);
        box.setPadding(pad, (int) (8 * dp), pad, 0);
        box.addView(field);
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("Notes for “" + name + "”")
                .setView(box)
                .setCancelable(false)
                .setPositiveButton("Submit", (d, w) -> saveNotes(k, name, field.getText().toString()))
                .setNegativeButton("Skip", (d, w) -> saveNotes(k, name, ""))
                .create();
        dialog.getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE);
        dialog.show();
        field.requestFocus();
    }

    private void saveNotes(String k, String name, String text) {
        io.execute(() -> {
            String err = null;
            try {
                store.saveNotes(k, name, text);
            } catch (IOException e) {
                err = e.getMessage();
            }
            String error = err;
            ui.post(() -> {
                if (error != null) setMessage("Couldn't save the notes: " + error, ERROR_RED);
                else if (!text.trim().isEmpty()) setMessage(message + "\nNotes saved.", messageColor);
            });
        });
    }

    // ---- screens ----

    private void showHome() {
        kind = null;
        LinearLayout col = column();
        col.addView(title("SA-ZL Evaluation"));
        TextView sub = label(14, Typeface.NORMAL);
        sub.setText("Part C: record evaluation runs. Runs are stored on this phone; no laptop is "
                + "needed. Copy them to the laptop later with partC/scripts/pull_runs.sh.");
        col.addView(sub);
        status = label(14, Typeface.NORMAL);
        status.setPadding(0, (int) (12 * dp), 0, (int) (12 * dp));
        col.addView(status);
        col.addView(bigButton("Video Streaming", v -> showKind("video")));
        col.addView(bigButton("AI Application", v -> showKind("ai")));
        setScreen(col);
        pageMessage = null;
        render();
    }

    private void showKind(String k) {
        if (!k.equals(kind)) {
            message = "";
            messageColor = Color.DKGRAY;
        }
        kind = k;
        LinearLayout col = column();
        col.addView(title("video".equals(k) ? "Video Streaming" : "AI Application"));
        TextView about = label(14, Typeface.NORMAL);
        about.setText("video".equals(k)
                ? "Opens SA-ZL Video Stream with tracing on: throughput, latency, jitter, stalls and failures "
                  + "between the glasses and the phone, and playback on the phone. Open SA-ZL Video Stream on "
                  + "the glasses too. Stop with the red bar in SA-ZL Video Stream."
                : "Opens SA-ZL AI Notes with a new session named after the run, recording the time from "
                  + "each snapshot (and from the end of each voice question) to the first word of "
                  + "the notes on the glasses. Stop with the red bar in SA-ZL AI Notes.");
        col.addView(about);
        status = label(13, Typeface.NORMAL);
        status.setPadding(0, (int) (10 * dp), 0, (int) (6 * dp));
        col.addView(status);
        startButton = bigButton("Start New Run", v -> askForName());
        col.addView(startButton);
        abortButton = button("Stop the active run", v -> abortRun());
        abortButton.setTextColor(ERROR_RED);
        col.addView(abortButton);
        progress = new ProgressBar(this);
        progress.setIndeterminate(true);
        col.addView(progress);
        pageMessage = label(15, Typeface.NORMAL);
        pageMessage.setPadding(0, (int) (8 * dp), 0, (int) (8 * dp));
        pageMessage.setTextIsSelectable(true);
        col.addView(pageMessage);
        TextView heading = label(14, Typeface.BOLD);
        heading.setText("Runs saved on this phone");
        heading.setPadding(0, (int) (12 * dp), 0, (int) (4 * dp));
        col.addView(heading);
        runList = new LinearLayout(this);
        runList.setOrientation(LinearLayout.VERTICAL);
        col.addView(runList);
        setScreen(col);
        render();
        loadRuns();
    }

    private void setBusy(boolean b, String text, int color) {
        busy = b;
        setMessage(text, color);
    }

    private void setMessage(String text, int color) {
        message = text;
        messageColor = color;
        render();
    }

    private void render() {
        RunStore.Active active = store.active();
        if (status != null) {
            if (active == null) {
                status.setText("No run recording.");
                status.setTextColor(Color.DKGRAY);
            } else {
                long s = (System.currentTimeMillis() - active.startedMs) / 1000;
                status.setText(String.format(java.util.Locale.US, "Recording “%s” (%s, %d:%02d)",
                        active.name, appName(active.kind), s / 60, s % 60));
                status.setTextColor(ERROR_RED);
            }
        }
        if (pageMessage == null) return;
        boolean activeHere = active != null && active.kind.equals(kind);
        pageMessage.setText(message);
        pageMessage.setTextColor(messageColor);
        progress.setVisibility(busy ? View.VISIBLE : View.GONE);
        startButton.setEnabled(!busy && active == null);
        abortButton.setVisibility(activeHere && !busy ? View.VISIBLE : View.GONE);
    }

    private void loadRuns() {
        String k = kind;
        if (k == null) return;
        io.execute(() -> {
            List<JSONObject> runs = store.list(k);
            ui.post(() -> {
                if (!k.equals(kind) || runList == null) return;
                runList.removeAllViews();
                if (runs.isEmpty()) {
                    TextView none = label(13, Typeface.NORMAL);
                    none.setText("No runs yet.");
                    runList.addView(none);
                }
                for (JSONObject r : runs) {
                    TextView t = label(13, Typeface.NORMAL);
                    JSONArray w = r.optJSONArray("warnings");
                    t.setText(r.optString("name") + "   " + r.optString("started_local") + "\n"
                            + r.optString("headline", "(not finished)")
                            + (w != null && w.length() > 0 ? "   ⚠ " + w.length() : ""));
                    t.setPadding(0, (int) (6 * dp), 0, (int) (6 * dp));
                    runList.addView(t);
                }
            });
        });
    }

    // ---- view helpers ----

    private void setScreen(View v) {
        container.removeAllViews();
        ScrollView scroll = new ScrollView(this);
        scroll.addView(v);
        container.addView(scroll);
    }

    private LinearLayout column() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (20 * dp);
        l.setPadding(pad, pad, pad, pad);
        return l;
    }

    private TextView title(String text) {
        TextView t = label(26, Typeface.BOLD);
        t.setText(text);
        t.setPadding(0, 0, 0, (int) (8 * dp));
        return t;
    }

    private TextView label(int sp, int style) {
        TextView t = new TextView(this);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTypeface(Typeface.DEFAULT, style);
        t.setTextColor(Color.DKGRAY);
        return t;
    }

    private Button bigButton(String text, View.OnClickListener onClick) {
        Button b = button(text, onClick);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        b.setMinHeight((int) (64 * dp));
        return b;
    }

    private Button button(String text, View.OnClickListener onClick) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setOnClickListener(onClick);
        return b;
    }
}
