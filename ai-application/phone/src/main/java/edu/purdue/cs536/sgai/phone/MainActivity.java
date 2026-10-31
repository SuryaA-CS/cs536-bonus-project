package edu.purdue.cs536.sgai.phone;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.util.TypedValue;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import edu.purdue.cs536.sgai.common.Link;

/**
 * Phone UI. On launch it connects to Claude with the built-in API key (from
 * local.properties at build time) and waits for the glasses. Once both are ready it shows
 * "Start new session". The glasses mirror the state on their display.
 */
public class MainActivity extends Activity implements GlassesServer.Listener {
    private static final String TAG = "SGAI.PhoneActivity";

    private enum Claude { CONNECTING, CONNECTED, FAILED }

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService background = Executors.newSingleThreadExecutor();
    private final ClaudeAccount account = new ClaudeAccount();

    private GlassesServer server;
    private String serverError;
    private volatile String glassesDevice;
    private volatile String glassesAddress;
    private Claude claude = Claude.CONNECTING;
    private String claudeError;
    private boolean claudeRetryable;

    private TextView glassesStatus;
    private TextView claudeStatus;
    private LinearLayout waitingView;
    private TextView waitingText;
    private LinearLayout problemView;
    private TextView problemText;
    private Button retryButton;
    private LinearLayout readyView;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        buildViews();

        server = new GlassesServer(this);
        try {
            server.start();
        } catch (IOException e) {
            Log.e(TAG, "server start failed", e);
            serverError = "Couldn't open port " + Link.CONTROL_PORT + ": " + e.getMessage();
        }
        connectToClaude();
    }

    @Override
    protected void onDestroy() {
        server.stop();
        background.shutdownNow();
        account.disconnect();
        super.onDestroy();
    }

    // ---- GlassesServer.Listener (background thread) ----

    @Override
    public void onGlassesChanged(String device, String address) {
        glassesDevice = device;
        glassesAddress = address;
        ui.post(this::render);
    }

    // ---- Claude ----

    private void connectToClaude() {
        String key = BuildConfig.ANTHROPIC_API_KEY;
        if (key.isEmpty()) {
            claude = Claude.FAILED;
            claudeRetryable = false;
            claudeError = "No API key was built into this app. Add anthropic.apiKey to "
                    + "ai-application/local.properties and rebuild.";
            render();
            return;
        }
        claude = Claude.CONNECTING;
        claudeError = null;
        render();
        background.execute(() -> {
            ClaudeAccount.Result result = account.connect(key);
            ui.post(() -> {
                claude = result.ok ? Claude.CONNECTED : Claude.FAILED;
                claudeError = result.ok ? null : result.message;
                claudeRetryable = !result.keyRejected;
                render();
            });
        });
    }

    private void startSession() {
        // Next step: the live note-taking session. For now this is where the flow ends.
        Toast.makeText(this, "Sessions aren't implemented yet.", Toast.LENGTH_SHORT).show();
    }

    // ---- UI ----

    private void render() {
        boolean connected = glassesDevice != null;

        glassesStatus.setText(connected
                ? "Glasses: connected (" + glassesDevice + ", " + glassesAddress + ")"
                : "Glasses: not connected");
        glassesStatus.setTextColor(connected ? Color.rgb(0, 140, 60) : Color.GRAY);
        switch (claude) {
            case CONNECTING:
                claudeStatus.setText("Claude: connecting…");
                claudeStatus.setTextColor(Color.GRAY);
                break;
            case CONNECTED:
                claudeStatus.setText("Claude: connected (" + account.modelName() + ", key "
                        + ClaudeAccount.mask(BuildConfig.ANTHROPIC_API_KEY) + ")");
                claudeStatus.setTextColor(Color.rgb(0, 140, 60));
                break;
            case FAILED:
                claudeStatus.setText("Claude: not connected");
                claudeStatus.setTextColor(Color.rgb(200, 30, 30));
                break;
        }

        waitingView.setVisibility(connected ? View.GONE : View.VISIBLE);
        problemView.setVisibility(connected && claude != Claude.CONNECTED ? View.VISIBLE : View.GONE);
        readyView.setVisibility(connected && claude == Claude.CONNECTED ? View.VISIBLE : View.GONE);

        StringBuilder w = new StringBuilder("Open SG Notes on your glasses.\n\n")
                .append("The glasses and this phone must be on the same Wi-Fi network, ")
                .append("or the glasses on this phone's hotspot.");
        List<String> ips = GlassesServer.localAddresses();
        w.append("\n\nThis phone: ").append(ips.isEmpty() ? "no Wi-Fi or hotspot network" : String.join(", ", ips));
        if (serverError != null) w.append("\n\nERROR: ").append(serverError);
        if (claude == Claude.FAILED) w.append("\n\nClaude: ").append(claudeError);
        waitingText.setText(w);

        problemText.setText(claude == Claude.CONNECTING ? "Connecting to Claude…" : claudeError);
        retryButton.setVisibility(claude == Claude.FAILED && claudeRetryable ? View.VISIBLE : View.GONE);

        // Mirror the state on the glasses.
        if (claude == Claude.CONNECTED) {
            server.setState(Link.AUTH_SIGNED_IN, "");
        } else {
            server.setState(Link.AUTH_SIGNED_OUT, claude == Claude.CONNECTING
                    ? "Connecting to Claude…" : "Couldn't connect to Claude. See your phone.");
        }
    }

    private void buildViews() {
        float dp = getResources().getDisplayMetrics().density;
        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (24 * dp);
        column.setPadding(pad, pad, pad, pad);

        TextView title = label(26, Typeface.BOLD);
        title.setText("SG Notes");
        column.addView(title);
        glassesStatus = label(14, Typeface.NORMAL);
        column.addView(glassesStatus);
        claudeStatus = label(14, Typeface.NORMAL);
        column.addView(claudeStatus);
        column.addView(spacer(dp, 24));

        // Waiting for glasses
        waitingView = section();
        waitingText = label(16, Typeface.NORMAL);
        waitingView.addView(waitingText);
        column.addView(waitingView);

        // Glasses connected, Claude not (yet) available
        problemView = section();
        problemText = label(16, Typeface.NORMAL);
        problemView.addView(problemText);
        retryButton = new Button(this);
        retryButton.setText("Retry");
        retryButton.setOnClickListener(v -> connectToClaude());
        problemView.addView(retryButton);
        column.addView(problemView);

        // Ready
        readyView = section();
        Button start = new Button(this);
        start.setText("Start new session");
        start.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        start.setMinHeight((int) (64 * dp));
        start.setOnClickListener(v -> startSession());
        readyView.addView(start);
        column.addView(readyView);

        ScrollView scroll = new ScrollView(this);
        scroll.setFitsSystemWindows(true); // keep content clear of status/navigation bars
        scroll.addView(column);
        setContentView(scroll);
    }

    private LinearLayout section() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    private TextView label(int sp, int style) {
        TextView t = new TextView(this);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTypeface(Typeface.DEFAULT, style);
        t.setPadding(0, 8, 0, 8);
        return t;
    }

    private View spacer(float dp, int height) {
        View v = new View(this);
        v.setLayoutParams(new LinearLayout.LayoutParams(1, (int) (height * dp)));
        return v;
    }
}
