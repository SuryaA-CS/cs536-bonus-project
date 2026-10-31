package edu.purdue.cs536.sgai.glass;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;

import edu.purdue.cs536.sgai.common.Link;

/**
 * Glasses UI. Connects to the phone app as soon as it is opened and shows where things stand;
 * all controls are on the phone.
 *
 * <p>Optional extra: {@code --es host <phone-ip>} skips discovery.
 */
public class MainActivity extends Activity {
    private static final int GREEN = Color.rgb(120, 255, 160);

    private final Handler ui = new Handler(Looper.getMainLooper());
    private TextView title;
    private TextView status;
    private TextView hint;
    private PhoneLink link;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // INMO's power manager force-stops apps while the display sleeps; stay awake while open.
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER);
        root.setBackgroundColor(Color.BLACK); // black is transparent on the glasses
        int pad = (int) (24 * getResources().getDisplayMetrics().density);
        root.setPadding(pad, pad, pad, pad);

        title = text(22, Typeface.BOLD);
        title.setText("SG Notes");
        status = text(18, Typeface.NORMAL);
        hint = text(14, Typeface.NORMAL);
        hint.setAlpha(0.75f);
        root.addView(title);
        root.addView(status);
        root.addView(hint);
        setContentView(root);
    }

    private TextView text(int sp, int style) {
        TextView t = new TextView(this);
        t.setTextColor(GREEN);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTypeface(Typeface.DEFAULT, style);
        t.setGravity(Gravity.CENTER);
        t.setPadding(0, 8, 0, 8);
        return t;
    }

    @Override
    protected void onStart() {
        super.onStart();
        link = new PhoneLink(this, getIntent().getStringExtra("host"), () -> ui.post(this::render));
        link.start();
        render();
    }

    @Override
    protected void onStop() {
        link.stop();
        link = null;
        super.onStop();
    }

    private void render() {
        PhoneLink l = link;
        if (l == null) return;
        switch (l.status()) {
            case SEARCHING:
                status.setText("Looking for your phone...");
                hint.setText("Open SG Notes on your phone.\nBoth devices must be on the same Wi-Fi or the phone's hotspot.");
                break;
            case CONNECTING:
                status.setText("Connecting to " + l.phoneAddress() + "...");
                hint.setText("");
                break;
            case CONNECTED:
                if (Link.AUTH_SIGNED_IN.equals(l.auth())) {
                    status.setText("Ready");
                    hint.setText("Tap \"Start new session\" on your phone.");
                } else {
                    status.setText("Connected to your phone");
                    hint.setText(l.message().isEmpty() ? "Connecting to Claude..." : l.message());
                }
                break;
        }
    }
}
